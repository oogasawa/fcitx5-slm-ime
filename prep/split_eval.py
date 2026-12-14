import os, shutil, sys
W = os.environ["W"]
sys.path.insert(0, W + "/fcitx5-slm-ime/prep")
from build_dataset_g import split_of
n_eval = n_selected = 0
for name in sorted(os.listdir(W + "/wiki_input")):
    if not name.endswith(("0.tsv", "5.tsv")):
        continue
    src = W + "/wiki_input/" + name
    if split_of(name[:-4] + "_pairs.tsv", 1, 1) == "test":
        shutil.copy(src, W + "/eval/wiki_input/")
        n_eval += 1
    else:
        os.symlink(src, W + "/wiki_input_ends05/" + name)
        n_selected += 1
print("eval chunks", n_eval, "selected chunks", n_selected)
