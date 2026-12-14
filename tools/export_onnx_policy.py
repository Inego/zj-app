"""Export the V2 play policy and check CPU inference against PyTorch."""

import argparse
import json
from pathlib import Path
import sys

import numpy as np
import onnx
import onnxruntime as ort
import torch

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--training-dir", type=Path, required=True)
parser.add_argument("--checkpoint", type=Path, required=True)
parser.add_argument("--output", type=Path, required=True)
parser.add_argument("--full-heads", action="store_true", help="Export all checkpoint heads (v2.2 through v2.5)")
parser.add_argument("--baseline", type=Path, help="Previous schema reference for policy parity and size")
args = parser.parse_args()
sys.path.insert(0, str(args.training_dir))

from dataset_v2 import FEATURE_SCHEMA, IN_CHANNELS, NUM_TILES
from model_v2 import BeliefAuxHeads, ZjNetV2, arch_from_checkpoint


OUTPUTS = {
    "policy_logits": (1, 76),
    "value_logits": (1, 53),
    "deal_in_logits": (1, 34),
    "opponent_over_25_logits": (1, 3),
    "opp_tenpai_logits": (1, 3),
    "opp_wait_logits": (1, 3, 34),
    "opp_over_25_any_logits": (1, 3),
    "opp_owner_logits": (1, 34, 4),
}


class PlayPolicy(torch.nn.Module):
    def __init__(self, model, full, belief, coach, phase3):
        super().__init__()
        self.model = model
        self.belief = belief
        self.coach = coach
        self.phase3 = phase3
        self.names = list(OUTPUTS)[:None if coach is not None else 8 if belief is not None else 4 if full else 1]

    def forward(self, features):
        if len(self.names) == 1:
            return (self.model.policy_logits(features),)
        out, tokens, pools = self.model.forward_with_context(features)
        if self.belief is not None:
            out.update(self.belief(tokens, pools))
        if self.coach is not None:
            base = torch.cat([out["opp_tenpai_logits"], out["opp_over_25_any_logits"]], 1)
            out.update(self.coach(tokens, pools, out["deal_in_logits"], base))
        if self.phase3 is not None:
            out.update(self.phase3.opponent(pools))
            out.update(self.phase3.actions(tokens, pools, self.model.target_context(features, tokens),
                                           out["self_combo_cond_logits"], frozen=out))
            # Emit in training units to bound FP32 differences on large logits.
            out["q_value"] = out["q_value"] / 25.0
        return tuple(out[name] for name in self.names)


def compact(graph):
    # Keep the public I/O names and FP32 weights. Shorten repeated exporter
    # paths on internal edges to keep the multi-head download small.
    # Torch flattens concat(mean, max, anchor) in the original policy.
    # Sharing pools with value/status otherwise adds a concat on bot turns.
    concats = {}
    for node in graph.node:
        if node.op_type == "Concat":
            axis = next(a.i for a in node.attribute if a.name == "axis")
            inputs = [edge for name in node.input for edge in concats.get((name, axis), [name])]
            del node.input[:]
            node.input.extend(inputs)
            concats[node.output[0], axis] = inputs

    names = {}
    constants = {}
    keep = []
    for i, tensor in enumerate(graph.initializer):
        names[tensor.name] = f"w{i}"
        tensor.name = f"w{i}"
    for node in graph.node:
        if node.op_type == "Constant":
            key = node.attribute[0].SerializeToString()
            if key in constants:
                names[node.output[0]] = constants[key]
                continue
            constants[key] = f"t{len(names)}"
        keep.append(node)
        node.ClearField("name")
        for i, name in enumerate(node.input):
            node.input[i] = names.get(name, name)
        for i, name in enumerate(node.output):
            if name and name not in OUTPUTS:
                names[name] = f"t{len(names)}"
                node.output[i] = names[name]
    del graph.node[:]
    graph.node.extend(keep)


def main():
    if FEATURE_SCHEMA != 1 or (IN_CHANNELS, NUM_TILES) != (96, 34):
        raise ValueError("The app requires V2 feature schema 1 (96 × 34)")
    torch.set_num_threads(1)
    checkpoint = torch.load(args.checkpoint, map_location="cpu", weights_only=True)
    model = ZjNetV2(arch_from_checkpoint(checkpoint))
    model.load_state_dict(checkpoint["model_state_dict"], strict=True)
    belief = None
    if args.full_heads and checkpoint.get("belief_state_dict") is not None:
        belief = BeliefAuxHeads(model.arch.width)
        belief.load_state_dict(checkpoint["belief_state_dict"], strict=True)
    coach = None
    props = {"zj.policy_schema": "v2.2" if args.full_heads else "v2.1"}
    if args.full_heads and "coach_state_dict" in checkpoint:
        from coach_heads import CoachAuxHeads
        if belief is None or not args.baseline:
            raise ValueError("Coach export requires belief weights and --baseline")
        props["zj.policy_schema"] = "v2.3"
        for key in ("self_pattern_ids", "opp_pattern_ids"):
            props["zj." + key] = json.dumps(checkpoint[key])
        p, q = len(checkpoint["self_pattern_ids"]), len(checkpoint["opp_pattern_ids"])
        coach = CoachAuxHeads.from_checkpoint(model.arch.width, checkpoint)
        OUTPUTS.update(self_pattern_uncond_logits=(1,p), self_pattern_cond_logits=(1,p),
                       deal_in_over_25_logits=(1,34), deal_in_payment_pred=(1,34),
                       deal_in_extra_liability_pred=(1,34), opp_pattern_logits=(1,3,q))
        if "self_combos" in checkpoint:
            combos = checkpoint["self_combos"]
            if combos != json.loads((args.training_dir / "self_combos.json").read_text()):
                raise ValueError("Combo vocabulary mismatch")
            props["zj.policy_schema"] = "v2.4"
            props["zj.self_combos"] = json.dumps(combos, separators=(",", ":"))
            OUTPUTS.update(self_combo_cond_logits=(1,len(combos)), self_win_logit=(1,1))
    phase3 = None
    if args.full_heads and "ev_variant" in checkpoint:
        from phase3_heads import Phase3Heads, OUTCOMES
        if props["zj.policy_schema"] != "v2.4" or tuple(checkpoint["phase3_outcomes"]) != OUTCOMES:
            raise ValueError("Expected Phase 2C and matching outcome order")
        phase3 = Phase3Heads.from_checkpoint(model.arch, checkpoint)
        OUTPUTS.update(q_value=(1,76), q_outcomes_logits=(1,76,3), q_combo_delta=(1,76,161),
                       q_combo_cond_logits=(1,76,161), opp_win_logit=(1,3),
                       opp_combo_cond_logits=(1,3,161))
        props.update({"zj.policy_schema": "v2.5", "zj.q_outcomes": json.dumps(OUTCOMES),
                      "zj.q_variant": checkpoint["ev_variant"], "zj.q_units": "25 points", "zj.q_point_scale": "25",
                      "zj.q_noise_floor": "null", "zj.q_rollout_noise_p90": "37.5",
                      "zj.q_rollout_worlds": "4", "zj.opp_seats": "[1,2,3]",
                      "zj.phase3_outputs": json.dumps(list(OUTPUTS)[-6:])})
    policy = PlayPolicy(model, args.full_heads, belief, coach, phase3).eval()

    rng = np.random.default_rng(52)
    sample = rng.integers(0, 256, (1, IN_CHANNELS, NUM_TILES)).astype(np.float32) / 255
    sample[:, 73] = 0
    args.output.parent.mkdir(parents=True, exist_ok=True)
    temporary = args.output.with_suffix(".tmp")
    try:
        with torch.no_grad():
            torch.onnx.export(
                policy, (torch.from_numpy(sample),), temporary,
                input_names=["features"], output_names=policy.names,
                opset_version=17, dynamo=False,
            )
        graph = onnx.load(temporary)
        if args.full_heads:
            compact(graph.graph)
        schema = props["zj.policy_schema"]
        onnx.helper.set_model_props(graph, props)
        onnx.checker.check_model(graph)
        onnx.save(graph, temporary)

        options = ort.SessionOptions()
        options.intra_op_num_threads = 1
        session = ort.InferenceSession(str(temporary), options, providers=["CPUExecutionProvider"])
        if coach is not None:
            original = ort.InferenceSession(str(args.baseline), options, providers=["CPUExecutionProvider"])
            reference = "v2.4" if phase3 else "v2.3" if schema == "v2.4" else "v2.2"
            if original.get_modelmeta().custom_metadata_map.get("zj.policy_schema") != reference:
                raise ValueError(f"Expected a {reference} reference")
            if phase3:
                for key, value in original.get_modelmeta().custom_metadata_map.items():
                    if key != "zj.policy_schema" and props.get(key) != value:
                        raise ValueError(f"Changed metadata {key}")
            delta = temporary.stat().st_size - args.baseline.stat().st_size
            if phase3 is None and delta >= (100000 if schema == "v2.4" else 150000):
                raise ValueError(f"Model grew by {delta} bytes")
        max_error = dict.fromkeys(policy.names, 0.0)
        with torch.no_grad():
            for target in [None, *range(NUM_TILES)]:
                sample[:, 73] = 0
                if target is not None:
                    sample[:, 73, target] = 1
                expected = policy(torch.from_numpy(sample))
                actual = session.run(None, {"features": sample})
                if coach is not None:
                    old = original.run(["policy_logits"], {"features": sample})[0]
                    if old.tobytes() != actual[0].tobytes():
                        raise ValueError(f"Policy bits changed for target {target}")
                for name, ref, result in zip(policy.names, expected, actual, strict=True):
                    if result.shape != OUTPUTS[name]:
                        raise ValueError(f"{name}: unexpected shape {result.shape}")
                    error = float(np.max(np.abs(result - ref.numpy())))
                    if not error < 5e-5:
                        raise ValueError(f"{name} target={target}: max error {error}")
                    max_error[name] = max(max_error[name], error)
        if coach is not None:
            print(f"Policy bit-identical to {reference} on all 35 cases, growth {delta} bytes")
        temporary.replace(args.output)
        print(f"Exported {model.arch.name} {schema} to {args.output} ({args.output.stat().st_size} bytes)")
        for name, error in max_error.items():
            print(f"{name}: CPU parity max error {error:.6g}")
    finally:
        temporary.unlink(missing_ok=True)


if __name__ == "__main__":
    main()
