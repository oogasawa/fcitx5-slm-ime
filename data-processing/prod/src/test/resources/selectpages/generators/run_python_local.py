# Runs fineweb/make_chunks.py (the real main()) against a local directory of Parquet files instead of Hugging Face.
# usage: run_python_local.py PARQUET_DIR COMMIT make_chunks.py ARGS...
import sys, os, types, importlib.util
pdir, commit, script = sys.argv[1], sys.argv[2], sys.argv[3]
sys.argv = [script] + sys.argv[4:]
sys.path.insert(0, os.path.dirname(script))
spec = importlib.util.spec_from_file_location("make_chunks", script)
mc = importlib.util.module_from_spec(spec); spec.loader.exec_module(mc)
class Info:  # HfApi().dataset_info(...).sha
    sha = commit
class FakeApi:
    def dataset_info(self, repo, revision=None): return Info()
class FakeFs:
    def ls(self, path, detail=False): return [os.path.join(pdir, n) for n in os.listdir(pdir)]
    def open(self, path, mode): return open(path, mode)
mc.HfApi = FakeApi; mc.HfFileSystem = FakeFs
mc.main()
