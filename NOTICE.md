# Third-party assets

- `app/src/main/res/font/space_mono_regular.ttf`, `space_mono_bold.ttf`, `space_mono_italic.ttf`:
  Space Mono, © 2016 The Space Mono Project Authors, SIL Open Font License 1.1.
  https://github.com/googlefonts/spacemono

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
