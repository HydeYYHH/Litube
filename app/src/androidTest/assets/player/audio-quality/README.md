# Independent AAC quality fixtures

Both AAC files last 600 seconds, matching OfflineWatchFixture metadata and its
HLS variants. A short alternative stream can reach EOF immediately when a valid
resume position is carried across video/audio mode switches.

The 64 and 128 kbit/s inputs are encoded independently. FFprobe measurements:

| File | Duration | Stream bit rate | SHA-256 |
| --- | --- | --- | --- |
| 64.m4a | 600.000 s | 64318 bit/s | 8ffff4e99c285513fe9e2524b742233d22f73e4e3f8e9c39491cc6dddd90ba88 |
| 128.m4a | 600.000 s | 128259 bit/s | b95400dd7a7514e468a571752e9e50ea3a475fbebd4e8d6cd8594330c4238fda |

Each was generated from its corresponding original 20-second fixture with:

```
ffmpeg -stream_loop -1 -i original.m4a -t 600 -vn -c:a aac -b:a <64k|128k> -ar 48000 -movflags +faststart output.m4a
```

The paired playback runner verifies both durations and bit rates before freezing
the experiment.
