"""Stage the same private X server and shared-frame helper as Linbox Web."""
from pathlib import Path
import sys

root = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(root / 'tools/linboxweb'))
import pack

# Keep packaging isolated from any concurrent browser build.
pack.WORK = Path(sys.argv[1]).resolve().parents[1]
pack.DEBS = pack.WORK / 'display-debs'
pack.DEBS.mkdir(exist_ok=True)
pack.LINUX = Path(sys.argv[1]).resolve()
pack.native_display()
