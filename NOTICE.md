# Third-party assets

- `app/src/main/res/font/heros_regular.otf`, `heros_bold.otf`: TeX Gyre Heros
  (GUST e-foundry), distributed under the GUST Font License.
  https://www.gust.org.pl/projects/e-foundry/tex-gyre/heros

# Third-party code

- `app/src/main/cpp/third_party/signalsmith-stretch/`: Signalsmith Stretch
  (pitch shifting and time-stretching), © Geraint Luff / Signalsmith Audio Ltd,
  MIT License. https://github.com/Signalsmith-Audio/signalsmith-stretch
- `app/src/main/cpp/third_party/signalsmith-linear/`: Signalsmith Linear (FFT and STFT,
  used by Signalsmith Stretch), © Signalsmith Audio, MIT License.
  https://github.com/Signalsmith-Audio/linear
- Oboe (Android audio library, via its AAR), © The Android Open Source Project,
  Apache License 2.0. https://github.com/google/oboe
- ONNX Runtime (runs the stem separation model, via its AAR), © Microsoft Corporation,
  MIT License. https://github.com/microsoft/onnxruntime

# Downloaded at run time

- Demucs `htdemucs_6s` (stem separation model), © Meta, Inc. and its affiliates, MIT License.
  https://github.com/facebookresearch/demucs. Modified from the ONNX export
  StemSplitio/htdemucs-6s-onnx (MIT); see the `model-htdemucs6s-v1` release.
