"""Runs pcrecomp's disasm32.py on an image whose code is split over several sections with gaps between them.

disasm32's last pass, close_dispatch_targets, reads each function extent with Disassembler.read_bytes, which returns
None when the extent starts in the unbacked tail of a section (virtual size past raw size, or the padding up to the
next section). The pass only guards against exceptions, so capstone gets None and the run stops. binkw32.dll has
eleven code sections and hits this. Here the reader the pass gets answers b"" instead, which decodes to nothing:
the extent adds no targets, as it would if the read had raised. Every other step runs unchanged.

usage: python tools/disasm32_sections.py <image> -o <output.json>
"""
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "ext/x86-recomp-lifter/reference/pcrecomp/tools/disasm"))

import disasm32  # noqa: E402

_close = disasm32.close_dispatch_targets


def close_dispatch_targets(read_va, *args, **kwargs):
    return _close(lambda va, n: read_va(va, n) or b"", *args, **kwargs)


disasm32.close_dispatch_targets = close_dispatch_targets

if __name__ == "__main__":
    raise SystemExit(disasm32.main())
