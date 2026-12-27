#!/usr/bin/env bash
set -euo pipefail

usage="rig.sh [-b vulkan|opengl] [-m MODS_DIR] [-w WORLD_DIR] [-s LAYER_DIR] [-r WxH] MC_VERSION SCRIPT OUT"
backend="" mods="" world="" layers="" size=1920x1080
while getopts b:m:w:s:r: flag; do
    case $flag in
    b) backend=$OPTARG ;; m) mods=$OPTARG ;; w) world=$OPTARG ;; s) layers=$OPTARG ;; r) size=$OPTARG ;;
    *) echo "$usage" >&2 && exit 2 ;;
    esac
done
shift $((OPTIND - 1))
[[ $# -eq 3 ]] || { echo "$usage" >&2 && exit 2; }
mc=$1 script=$2 out=$(realpath -m "$3") here=$(cd "$(dirname "$0")" && pwd)
gradle=${GRADLE:-gradle}
[[ ! -e $out ]] || { echo "rig.sh: $out exists" >&2 && exit 2; }
run=$out/run
mkdir -p "$run/saves" "$run/resourcepacks" "$run/config"
[[ -z $world ]] || cp -R "$world" "$run/saves/proto"

for kind in syntax link uniform; do
    pack=$run/resourcepacks/broken-$kind
    shaders=$pack/assets/odyssey_ui_proto/shaders
    mkdir -p "$shaders"
    echo '{"pack":{"description":"broken","pack_format":15,"supported_formats":[15,999],"min_format":15,"max_format":999}}' >"$pack/pack.mcmeta"
    cp "$here/src/main/resources/assets/odyssey_ui_proto/shaders/ui.fsh" "$shaders/"
done
sed -i 's/void main() {/void main() { this is not glsl;/' "$run/resourcepacks/broken-syntax/assets/odyssey_ui_proto/shaders/ui.fsh"
sed -i 's/flat in vec4 vShape/flat in ivec3 vShape/; s/AT(2) flat in ivec3 vShape;/AT(2) flat in ivec3 vShapeRaw; vec4 vShape = vec4(vShapeRaw, 0.0);/; s/flat in ivec2 vRole;/flat in vec4 vRoleRaw; ivec2 vRole = ivec2(vRoleRaw.xy);/' "$run/resourcepacks/broken-link/assets/odyssey_ui_proto/shaders/ui.fsh"
sed -i 's/void main() {/uniform sampler2D Missing; void main() { fragColor = texture(Missing, gl_FragCoord.xy); if (fragColor.a > 2.0) return;/' "$run/resourcepacks/broken-uniform/assets/odyssey_ui_proto/shaders/ui.fsh"

wynn=${WYNN_PACK:-$HOME/.cache/sequoia-bridge-rig/wynncraft.zip}
if [[ $script == *wynn* ]]; then
    ln -s "$wynn" "$run/resourcepacks/wynncraft.zip"
    echo "[prefix]$(dirname "$wynn")" >"$run/allowed_symlinks.txt"
fi
if [[ -d ${mods:-/none}/shaderpacks ]]; then
    cp -R "$mods/shaderpacks" "$run/"
    printf 'enableShaders=true\nshaderPack=%s\n' "$(ls "$mods/shaderpacks" | head -1)" >"$run/config/iris.properties"
fi
packs='["vanilla","fabric"]'
[[ -z ${START_PACK:-} ]] || packs="[\"vanilla\",\"fabric\",\"file/$START_PACK\"]"
cat >"$run/options.txt" <<E2
onboardAccessibility:false
pauseOnLostFocus:false
soundCategory_master:0.0
tutorialStep:none
skipMultiplayerWarning:true
joinedFirstServer:true
narrator:0
guiScale:3
enableVsync:false
maxFps:250
renderDistance:6
resourcePacks:$packs
E2

runtime=${XDG_RUNTIME_DIR:-/run/user/$(id -u)}
echo "127.0.0.1 localhost" >"$out/hosts"
gpu=$(grep -lx 0x10de /sys/class/drm/renderD*/device/vendor | cut -d/ -f5 | head -1)
cat >"$out/sway.cfg" <<E2
output HEADLESS-1 mode $size
xwayland enable
default_border none
exec sh -c 'echo "export WAYLAND_DISPLAY=\$WAYLAND_DISPLAY DISPLAY=\$DISPLAY" > $out/sway.env'
E2
env -u WAYLAND_DISPLAY -u DISPLAY -u SWAYSOCK XDG_RUNTIME_DIR="$runtime" WLR_BACKENDS=headless WLR_LIBINPUT_NO_DEVICES=1 \
    WLR_RENDERER=gles2 WLR_RENDER_DRM_DEVICE="/dev/dri/$gpu" setsid sway --unsupported-gpu -c "$out/sway.cfg" >"$out/sway.log" 2>&1 &
sway=$!
trap 'kill -- -$sway 2>/dev/null || true' EXIT
for _ in {1..40}; do
    if [[ -s $out/sway.env ]]; then break; fi
    sleep 0.25
done
source "$out/sway.env"

export ALSOFT_DRIVERS=null __GLX_VENDOR_LIBRARY_NAME=nvidia VK_DRIVER_FILES=/usr/share/vulkan/icd.d/nvidia_icd.json
export __EGL_VENDOR_LIBRARY_FILENAMES=/usr/share/glvnd/egl_vendor.d/10_nvidia.json
args="--username ProtoRig --quickPlaySingleplayer proto --width ${size%x*} --height ${size#*x}"
[[ -z $backend ]] || args+=" --graphicsBackend $backend"
if [[ -n $layers ]]; then
    export VK_ADD_LAYER_PATH=$layers LD_LIBRARY_PATH=${LAYER_LIB:-} VK_LAYER_VALIDATE_SYNC=${VALIDATE_SYNC:-0}
    args+=" --vulkanValidation"
fi
"$gradle" -p "$here" --no-daemon --offline -q -Pmc="$mc" rig -PrigDir="$run" ${mods:+-PrigMods="$mods"} -PrigArgs="$args" \
    -PrigJvm="-Xmx2500M -Djdk.net.hosts.file=$out/hosts -Dproto.rig=$script ${RIG_JVM:-}" ${JAVA_PATHS:+-Porg.gradle.java.installations.paths="$JAVA_PATHS"} >"$out/client.log" 2>&1 </dev/null || echo "client exit $?"
grep -aE '\[proto\]|Using graphics|Validation Error|VUID|crash' "$out/client.log" | cut -c1-600 | head -80
