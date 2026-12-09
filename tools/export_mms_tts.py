"""Meta MMS o'zbekcha ovoz modelini (facebook/mms-tts-uzb-script_cyrillic) ONNX ga o'tkazish.

GitHub Actions'da avtomatik ishlaydi. Natija: <chiqish>/model.onnx, vocab.json, meta.json
Ishlatish: python tools/export_mms_tts.py app/src/main/assets/tts_uz
"""
import json
import os
import shutil
import sys

import numpy as np
import torch
from transformers import VitsModel, VitsTokenizer

MODEL = "facebook/mms-tts-uzb-script_cyrillic"


class Wrapper(torch.nn.Module):
    def __init__(self, model):
        super().__init__()
        self.model = model

    def forward(self, input_ids):
        return self.model(input_ids=input_ids).waveform


def main(out_dir: str) -> None:
    os.makedirs(out_dir, exist_ok=True)
    torch.manual_seed(0)
    tok = VitsTokenizer.from_pretrained(MODEL)
    model = VitsModel.from_pretrained(MODEL).eval()

    sample = tok("салом, бу синов матни.", return_tensors="pt").input_ids
    onnx_path = os.path.join(out_dir, "model.onnx")
    export_kwargs = dict(
        input_names=["input_ids"],
        output_names=["waveform"],
        dynamic_axes={"input_ids": {1: "length"}, "waveform": {1: "samples"}},
        opset_version=17,
    )
    with torch.no_grad():
        try:
            torch.onnx.export(Wrapper(model), (sample,), onnx_path, dynamo=False, **export_kwargs)
        except TypeError:  # eski torch versiyalarida "dynamo" parametri yo'q
            torch.onnx.export(Wrapper(model), (sample,), onnx_path, **export_kwargs)

    with open(os.path.join(out_dir, "vocab.json"), "w", encoding="utf-8") as f:
        json.dump(tok.get_vocab(), f, ensure_ascii=False)
    meta = {
        "sampling_rate": int(model.config.sampling_rate),
        "add_blank": bool(getattr(tok, "add_blank", True)),
        "do_lower_case": bool(getattr(tok, "do_lower_case", True)),
        "model": MODEL,
    }
    with open(os.path.join(out_dir, "meta.json"), "w", encoding="utf-8") as f:
        json.dump(meta, f, ensure_ascii=False)

    # Tekshiruv: turli uzunlikdagi matnlar bilan ishlashi kerak
    import onnxruntime as ort

    sess = ort.InferenceSession(onnx_path, providers=["CPUExecutionProvider"])
    for text in ["салом", "бугун ҳаво жуда яхши, кўчага чиқамиз."]:
        ids = tok(text, return_tensors="np").input_ids.astype(np.int64)
        wav = sess.run(None, {"input_ids": ids})[0]
        print(f"OK: {text!r} -> {wav.shape[-1] / meta['sampling_rate']:.2f} s")
        if wav.size < 1000:
            raise RuntimeError("Ovoz juda qisqa chiqdi — eksport noto'g'ri")


if __name__ == "__main__":
    out = sys.argv[1] if len(sys.argv) > 1 else "tts_uz"
    try:
        main(out)
    except Exception:
        # Xato bo'lsa yarim tayyor fayllarni o'chiramiz — ilova tizim ovoziga o'tadi
        shutil.rmtree(out, ignore_errors=True)
        raise
