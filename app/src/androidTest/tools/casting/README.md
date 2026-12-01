# Casting interoperability tests

These tests need an independent receiver that can decode the supplied media.
Use a seekable MP4 of at least 25 seconds. `media_sample_server.py` serves media;
`quality_samples.py` generates H.264/AAC fixtures with ffmpeg.

```sh
python media_sample_server.py --file sample.mp4 --bind PC_IP --port 48081
```

Install matching debug application and test APKs, then invoke
`com.hhst.litube.debug.test/com.hhst.youtubelite.ContentTestRunner` with
`network=1` and one of these classes:

| Test | Required arguments |
| --- | --- |
| `cast.DlnaSoftwareRendererAndroidTest` | `dlnaDescriptionUrl`, `dlnaMediaUrl` |
| `cast.CastSoftwareReceiverAndroidTest` | `castReceiverHost`, `castReceiverPort`, `castMediaUrl` |
| `cast.CastQualitySoftwareReceiverAndroidTest` | `qualityRoute` (`dlna` or `chromecast`), `qualityMediaBase`, and either `dlnaDescriptionUrl` or `castReceiverHost` / `castReceiverPort` |

Class names are relative to `com.hhst.youtubelite`. DLNA uses the SSDP
`LOCATION` description URL. Enable UPnP rendering and remote control on the receiver.

For emulator media forwarding, run `adb forward tcp:48082 tcp:48082` and pass
`dlnaProxyEndpoint=http://127.0.0.1:48082`, `dlnaProxyListenPort=48082` and
`dlnaMediaBytes=FILE_SIZE`. Quality tests instead use `qualityProxyPort=48082`.
The advertised endpoint and forwarded port must match. Remove the forward afterward.

The tests replace the receiver's current playback and stop it when finished.
Passing local HTTP fixtures does not establish receiver compatibility.
