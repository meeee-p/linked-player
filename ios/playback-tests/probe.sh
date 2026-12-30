#!/bin/bash
# Temporary: songs of every kind, 65.9 s (and 150.9 s) long, for ProbeTests.
set -e; mkdir -p "$1"; cd "$1"
ff() { ffmpeg -nostdin -v error -y "$@"; }
for d in 65.9 150.9; do
ff -f lavfi -i "anoisesrc=d=$d:c=pink:r=44100:a=0.02" -ac 2 -metadata title=T -metadata artist=A src$d.flac
ff -i src$d.flac -map 0:a:0 -b:a 320k -f mp3 - > cbr320-$d.mp3 < /dev/null
done
ff -f lavfi -i "color=red:s=900x900,noise=alls=80:allf=t" -frames:v 1 c.jpg
ff -i src65.9.flac -i c.jpg -map 0:a -map 1:v -c copy -disposition:v attached_pic art.flac
ff -i src65.9.flac -b:a 128k -f mp3 - > cbr128.mp3 < /dev/null
ff -i art.flac -b:a 320k -f mp3 - > convart.mp3 < /dev/null
ff -f lavfi -i "anoisesrc=d=33:r=44100:a=0.3" -f lavfi -i "sine=d=32.9:r=44100" -filter_complex "[1][0]concat=v=0:a=1" -ac 2 mix.wav
ff -i mix.wav -q:a 2 vbrxing.mp3
ff -i mix.wav -q:a 2 -write_xing 0 vbrnoxing.mp3
ff -i src65.9.flac -c:a aac -b:a 256k aac.m4a
ff -i src65.9.flac -c:a alac alac.m4a
ff -i src65.9.flac -ar 96000 -sample_fmt s32 hires.flac
ff -f lavfi -i "sine=d=8" next.wav
ls -la
# Shorter ones, for the app's own player.
ff -f lavfi -i "anoisesrc=d=30.9:c=pink:r=44100:a=0.02" -ac 2 s.flac
ff -i s.flac -i c.jpg -map 0:a -map 1:v -c copy -disposition:v attached_pic s-art.flac
ff -i s.flac -ar 96000 -sample_fmt s32 s-hires.flac
ff -i s.flac -c:a aac -b:a 256k s-aac.m4a
ff -i s.flac -c:a alac s-alac.m4a
ff -i s.flac -q:a 0 s-vbr.mp3
ff -i s.flac -map 0:a:0 -b:a 320k -f mp3 - > s-conv.mp3 < /dev/null
