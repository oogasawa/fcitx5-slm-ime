#!/bin/bash
# Records the demo of README.md: types a Japanese passage into gedit through fcitx5-slm-ime, with the live conversion
# off, on a virtual display of its own.
#
# The passage is quoted from Tobias Dantzig, "Number: The Language of Science" (edited by Joseph Mazur), in the
# Japanese translation by Jun Mizutani (Nikkei BP, 2007, ISBN 978-4-8222-4573-3), pp. 43-44.
#
# Usage: docs/demo/record-demo.sh OUT_DIR      writes typing-demo.mp4, typing-demo.gif and book.txt to OUT_DIR
#
# Run it in a container or virtual machine that has the engine and a model installed, not on a desktop in use: it
# writes ~/.config/fcitx5. It needs (Ubuntu 24.04): xvfb openbox gedit xdotool ffmpeg dbus-x11 fcitx5
# fcitx5-frontend-gtk3 fonts-noto-cjk fonts-dejavu-core libglib2.0-bin
set -euo pipefail
OUT=$(realpath "${1:?the output directory is not given}")
mkdir -p "$OUT"

# The session bus of fcitx5 and gedit: the script runs itself again inside one
if [ -z "${DEMO_IN_SESSION:-}" ]; then
    DEMO_IN_SESSION=1 exec dbus-run-session -- "$0" "$OUT"
fi

export DISPLAY=:97 LANG=C.UTF-8 GTK_IM_MODULE=fcitx XMODIFIERS=@im=fcitx GDK_BACKEND=x11 GSETTINGS_BACKEND=memory
WIDTH=1280 HEIGHT=560
KEY_DELAY_MS=190    # xdotool waits half of it: about 95 ms between two keys, an ordinary typing speed
CAPTION='fcitx5-slm-ime  -  one Space converts the whole sentence, on the CPU alone (no GPU)'

# The settings of fcitx5: SLM IME only, the live conversion off
conf=~/.config/fcitx5
rm -rf "$conf" && mkdir -p "$conf/conf"
cat > "$conf/profile" <<'P'
[Groups/0]
Name=Default
Default Layout=us
DefaultIM=llm-ime

[Groups/0/Items/0]
Name=llm-ime
Layout=

[GroupOrder]
0=Default
P
echo 'LiveConversion=False' > "$conf/conf/llm-ime.conf"
echo 'Font="Noto Sans CJK JP 13"' > "$conf/conf/classicui.conf"

# Stops everything this script started
stop() { kill $(jobs -p) 2> /dev/null || true; }
trap stop EXIT

Xvfb $DISPLAY -screen 0 ${WIDTH}x${HEIGHT}x24 > /dev/null 2>&1 &
sleep 1
# No window frames; the window fills the display
mkdir -p ~/.config/openbox
cat > ~/.config/openbox/rc.xml <<'P'
<openbox_config xmlns="http://openbox.org/3.4/rc"><applications>
<application class="*" type="normal"><decor>no</decor><maximized>yes</maximized><focus>yes</focus></application>
</applications></openbox_config>
P
openbox > /dev/null 2>&1 &
fcitx5 --disable=wayland > "$OUT/fcitx5.log" 2>&1 &
sleep 3
: > "$OUT/book.txt"
mkdir -p ~/.config/glib-2.0/settings
cat > ~/.config/glib-2.0/settings/keyfile <<'P'
[org/gnome/gedit/preferences/editor]
use-default-font=false
editor-font='Noto Sans CJK JP 20'
wrap-mode='char'
display-line-numbers=true
highlight-current-line=true
P
GSETTINGS_BACKEND=keyfile gedit "$OUT/book.txt" > "$OUT/gedit.log" 2>&1 &
sleep 4
xdotool mousemove $((WIDTH / 2)) $((HEIGHT - 5))

# Types romaji at the speed of the demo
type_romaji() { xdotool type --delay $KEY_DELAY_MS "$1"; }
# Presses keys one by one, slowly enough to be followed by eye
press() { for key in "$@"; do xdotool key "$key"; sleep 0.7; done; }

ffmpeg -y -loglevel error -f x11grab -framerate 15 -video_size ${WIDTH}x${HEIGHT} -draw_mouse 0 -i $DISPLAY \
    -vf "drawtext=text='$CAPTION':fontsize=18:fontcolor=0x202020:x=w-tw-16:y=h-th-12:box=1:boxcolor=white:boxborderw=6" \
    -c:v libx264 -crf 20 -pix_fmt yuv420p -movflags +faststart "$OUT/typing-demo.mp4" < /dev/null &
recorder=$!
sleep 1.5

type_romaji 'sanjutsuha,junsuisuugakumoouyousuugakumofukumesubetenosuugakunododaida.'
sleep 0.5; press space; sleep 1; press Return
type_romaji 'korehaarayurukagakunonakademomottomoyuuyoudeari,ippantaishuunoaidadekoreijounifukyuushiteirugakumonbunnyahaosorakunaidarou.'
sleep 0.5; press space; sleep 1.5; press Return Return
type_romaji 'sorenitaishitesuuronha,mottomoouyounitoboshiisuugakunobunnyada.'
sleep 0.5; press space; sleep 1; press Return
type_romaji 'koremadegijutsunoshinponinanimoeikyouwooyoboshitekonakattadakedenaku,junsuisuugakunoryouikidemotsunenikoritsushitaichiwoshime,kagakuzentaitohawazukanamusubitsukishikamotteinai.'
sleep 0.5; press space; sleep 1.5; press Return Return
type_romaji 'bunkashiwojitsuyoumendakedekaishakushitagaruhitonara,sanjutsunohougasuuronnyorisakiniumaretatoketsuronduketakunarudarou.'
# The fifth phrasal unit comes out in kana; the passage has its second candidate, which is in kanji
sleep 0.5; press space; sleep 1; press Right Right Right Right; sleep 0.5; press space; sleep 1; press Return
type_romaji 'shikashishinjitsuhasonogyakuda.'
sleep 0.5; press space; sleep 1; press Return
type_romaji 'seisuuronhasuugakunonakademomottomofuruibunnyadeari,ippou,gendainosanjutsuhayatto400saininattatokoronanodearu.'
sleep 0.5; press space; sleep 1.5; press Return
sleep 2.5

kill -INT $recorder; wait $recorder || true
press ctrl+s
ffmpeg -y -loglevel error -i "$OUT/typing-demo.mp4" \
    -vf 'fps=5,scale=960:-1:flags=lanczos,split[a][b];[a]palettegen=max_colors=64[p];[b][p]paletteuse=dither=none' \
    "$OUT/typing-demo.gif"
cat "$OUT/book.txt"
