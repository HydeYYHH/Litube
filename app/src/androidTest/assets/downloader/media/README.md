# Download media fixtures

`edited_aac.m4a` and `edited_avc_aac.mp4` are synthetic three-second FFmpeg
fixtures, trimmed by a 250 ms MP4 edit. They include valid negative decoder
preroll. Both decode completely with FFmpeg. The Android regression also
decodes and seeks the original and exported files and compares packet payloads
and presentation timestamps (including AAC encoder delay).

The audio source is `sine=frequency=997:sample_rate=48000:duration=3` encoded as
64 kbit/s AAC. The video adds `testsrc2=size=160x96:rate=24:duration=3`, encoded
with `libx264 -preset ultrafast -pix_fmt yuv420p -g 48 -bf 2`.
Both use `-output_ts_offset -0.25 -avoid_negative_ts disabled -movflags +faststart`.

SHA-256:

- `edited_aac.m4a`: `647330f544e7b37151165a73b5304a3ea058e794b7e1e42f626362aaa0ae3078`
- `edited_avc_aac.mp4`: `9d6c1936606f327a901a6f99386166f8bfcb80c26a87df048563904f9ffa40e8`

The existing `fragmented_aac.m4a` and `fragmented_avc_aac.mp4` exercise the
fragmented MP4 extractor independently of these edited MP4 inputs.
