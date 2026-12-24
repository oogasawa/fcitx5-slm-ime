#!/bin/sh
# Starts the conversion server of fcitx5-slm-ime on 127.0.0.1:8190.
# Only the engine that reads the token in $XDG_DATA_HOME/slm-ime/server-token may use the server.
set -e
data="${XDG_DATA_HOME:-$HOME/.local/share}/slm-ime"
# The token lets only the user's engine use the server, and the user dictionary holds the user's words: only the
# user may read them.
umask 077
mkdir -p "$data"
chmod 700 "$data"
cd "$data"
# The PyTorch native libraries are in the package; DJL does not download them.
export DJL_CACHE_DIR=/usr/lib/slm-ime-server/djl-cache
# The package has only the CPU libraries of PyTorch; without this DJL picks the CUDA ones on a host with a GPU and tries to download them.
export PYTORCH_FLAVOR=cpu
model=/usr/share/slm-ime/model
# The Java runtime of the package (made by jlink). The libjvmcicompiler library is not in it.
java=/usr/lib/slm-ime-server/runtime/bin/java
# On aarch64 the cores are of two kinds, and PyTorch with a thread on every core is slower than with a few:
# 0.85 s per conversion with 20 threads and 0.13 s with 8 threads on a machine with 20 cores.
if [ "$(uname -m)" = aarch64 ]; then
    # DJL publishes PyTorch for Linux on aarch64 only as the precxx11 build, and does not add the suffix to a
    # flavor that is given to it.
    export PYTORCH_FLAVOR=cpu-precxx11
    export OMP_NUM_THREADS="${OMP_NUM_THREADS:-8}"
fi
# shellcheck disable=SC2086
exec "$java" -XX:+IgnoreUnrecognizedVMOptions -XX:-UseJVMCICompiler --enable-native-access=ALL-UNNAMED -Xmx2g \
    -Dmodel.dir="$model" -Dtokenizer="$model/tokenizer.json" \
    -Dtoken.file="$data/server-token" ${SLM_IME_JAVA_OPTS} \
    -jar /usr/share/java/slm-ime-server.jar --server 8190
