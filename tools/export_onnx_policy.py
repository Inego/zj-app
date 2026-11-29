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
args = parser.parse_args()
sys.path.insert(0, str(args.training_dir))

from dataset_v2 import FEATURE_SCHEMA, IN_CHANNELS, NUM_TILES
from model_v2 import ZjNetV2, arch_from_checkpoint


class PlayPolicy(torch.nn.Module):
    def __init__(self, model):
        super().__init__()
        self.model = model

    def forward(self, features):
        return self.model.policy_logits(features)


def main():
    if FEATURE_SCHEMA != 1 or (IN_CHANNELS, NUM_TILES) != (96, 34):
        raise ValueError("The app requires V2 feature schema 1 (96 × 34)")
    torch.set_num_threads(1)
    checkpoint = torch.load(args.checkpoint, map_location="cpu", weights_only=True)
    model = ZjNetV2(arch_from_checkpoint(checkpoint))
    model.load_state_dict(checkpoint["model_state_dict"], strict=True)
    policy = PlayPolicy(model).eval()

    rng = np.random.default_rng(52)
    sample = rng.integers(0, 256, (1, IN_CHANNELS, NUM_TILES)).astype(np.float32) / 255
    sample[:, 73] = 0
    args.output.parent.mkdir(parents=True, exist_ok=True)
    temporary = args.output.with_suffix(".tmp")
    try:
        with torch.no_grad():
            torch.onnx.export(
                policy, (torch.from_numpy(sample),), temporary,
                input_names=["features"], output_names=["policy_logits"],
                opset_version=17, dynamo=False,
            )
        graph = onnx.load(temporary)
        onnx.helper.set_model_props(graph, {"zj.policy_schema": "v2.1"})
        onnx.checker.check_model(graph)
        onnx.save(graph, temporary)

        options = ort.SessionOptions()
        options.intra_op_num_threads = 1
        session = ort.InferenceSession(str(temporary), options, providers=["CPUExecutionProvider"])
        max_error = 0.0
        with torch.no_grad():
            for target in [None, *range(NUM_TILES)]:
                sample[:, 73] = 0
                if target is not None:
                    sample[:, 73, target] = 1
                expected = policy(torch.from_numpy(sample)).numpy()
                actual, = session.run(["policy_logits"], {"features": sample})
                np.testing.assert_allclose(actual, expected, rtol=1e-4, atol=5e-5)
                max_error = max(max_error, float(np.max(np.abs(actual - expected))))
        temporary.replace(args.output)
        print(f"Exported {model.arch.name} to {args.output}; CPU parity max error {max_error:.3g}")
    finally:
        temporary.unlink(missing_ok=True)


if __name__ == "__main__":
    main()
