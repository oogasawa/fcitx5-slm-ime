# usage: run_select_py.sh INPUT_DIR(sel) HOME_DIR OUT_DIR TARGET
set -e
IN=$1; H=$2; OUT=$3; T=$4
rm -rf $OUT; mkdir -p $OUT; cd $OUT; ln -s $IN/sim sim; ln -s $IN/newfw newfw
HOME=$H nice -n 19 python3 -c "
import sys,runpy
sys.argv=['select_pages.py','$T']
runpy.run_path('/home/devteam/works/fcitx5-slm-ime/fineweb/select_pages.py',run_name='__main__')
" | tee stdout.txt
