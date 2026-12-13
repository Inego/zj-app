"""Export the V2 play policy and check CPU inference against PyTorch."""

import argparse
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
parser.add_argument("--full-heads", action="store_true", help="Export v2.2 coaching outputs")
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
    def __init__(self, model, full, belief):
        super().__init__()
        self.model = model
        self.belief = belief
        self.names = list(OUTPUTS)[:8 if belief is not None else 4 if full else 1]

    def forward(self, features):
        if len(self.names) == 1:
            return (self.model.policy_logits(features),)
        out, tokens, pools = self.model.forward_with_context(features)
        if self.belief is not None:
            out.update(self.belief(tokens, pools))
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
    for node in graph.node:
        node.ClearField("name")
        for i, name in enumerate(node.input):
            node.input[i] = names.get(name, name)
        for i, name in enumerate(node.output):
            if name and name not in OUTPUTS:
                names[name] = f"t{len(names)}"
                node.output[i] = names[name]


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
    policy = PlayPolicy(model, args.full_heads, belief).eval()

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
        schema = "v2.2" if args.full_heads else "v2.1"
        onnx.helper.set_model_props(graph, {"zj.policy_schema": schema})
        onnx.checker.check_model(graph)
        onnx.save(graph, temporary)

        options = ort.SessionOptions()
        options.intra_op_num_threads = 1
        session = ort.InferenceSession(str(temporary), options, providers=["CPUExecutionProvider"])
        max_error = dict.fromkeys(policy.names, 0.0)
        with torch.no_grad():
            for target in [None, *range(NUM_TILES)]:
                sample[:, 73] = 0
                if target is not None:
                    sample[:, 73, target] = 1
                expected = policy(torch.from_numpy(sample))
                actual = session.run(None, {"features": sample})
                for name, ref, result in zip(policy.names, expected, actual, strict=True):
                    if result.shape != OUTPUTS[name]:
                        raise ValueError(f"{name}: unexpected shape {result.shape}")
                    error = float(np.max(np.abs(result - ref.numpy())))
                    if not error < 5e-5:
                        raise ValueError(f"{name} target={target}: max error {error}")
                    max_error[name] = max(max_error[name], error)
        temporary.replace(args.output)
        print(f"Exported {model.arch.name} {schema} to {args.output} ({args.output.stat().st_size} bytes)")
        for name, error in max_error.items():
            print(f"{name}: CPU parity max error {error:.6g}")
    finally:
        temporary.unlink(missing_ok=True)


if __name__ == "__main__":
    main()
