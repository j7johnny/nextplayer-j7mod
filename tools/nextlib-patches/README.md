# nextlib patches

Next Player decodes through [nextlib](https://github.com/anilbeesetti/nextlib). These patches
apply to the nextlib release pinned in `gradle/libs.versions.toml` (`nextlib`), and the
`Custom build` workflow applies them and builds the app against the patched source.

- `0001-legacy-codecs.patch`: adds FFmpeg decoders for older formats (RealVideo 1-4 and
  RealAudio Cook, 14.4, 28.8, Sipro and ATRAC3 in RM/RMVB; DivX 3 and MS-MPEG4; WMV 7/9, VC-1,
  WMA 1 and WMA Pro; Sorenson Spark, VP6 and Nellymoser in FLV; SVQ1/SVQ3, MJPEG, Cinepak,
  Theora; MS and IMA ADPCM).

To build locally:

```sh
git clone --branch v1.12.0-rc02-0.21.0 https://github.com/anilbeesetti/nextlib.git ../nextlib
git -C ../nextlib apply "$PWD/tools/nextlib-patches/0001-legacy-codecs.patch"
./gradlew :app:assembleDebug -PnextlibPath=../nextlib
```

The `Custom build` workflow builds the `j7mod` build type (a release build signed with the
repository debug key) and publishes it as a GitHub release.

The first build compiles FFmpeg for four ABIs, which needs the Android NDK and CMake versions
named in nextlib's catalog, plus `ninja`, `nasm`, `gperf`, `meson` and `pkg-config`.
