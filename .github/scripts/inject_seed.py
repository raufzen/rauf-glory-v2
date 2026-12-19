#!/usr/bin/env python3
"""Write BuildSeed.kt from the RGX_SEED_B64 secret (masked with 0x5C).

The raw seed is never written anywhere: only seed XOR 0x5C is stored in the
generated Kotlin file, and that file lives only inside the CI runner.
"""
import base64
import os
import pathlib
import sys

XOR_MASK = 0x5C
OUT = pathlib.Path("app/src/main/java/com/rauf/gloryv2/BuildSeed.kt")

seed_b64 = os.environ.get("RGX_SEED_B64", "").strip()
if seed_b64:
    try:
        seed = base64.b64decode(seed_b64, validate=True)
    except Exception:
        sys.exit("RGX_SEED_B64 is not valid base64")
    if len(seed) != 32:
        sys.exit("RGX_SEED_B64 must decode to exactly 32 bytes")
    source = "injected from the RGX_SEED_B64 repository secret"
else:
    seed = bytes(32)
    source = "placeholder (RGX_SEED_B64 secret not set)"

masked = bytes(b ^ XOR_MASK for b in seed)
rows = []
for i in range(0, 32, 4):
    rows.append("        " + ", ".join("0x%02X.toByte()" % b for b in masked[i:i + 4]))
body = ",\n".join(rows)

OUT.write_text(
    "package com.rauf.gloryv2\n\n"
    "// Generated at build time: %s.\n"
    "// Do not edit by hand; the real value is never committed.\n"
    "internal object BuildSeed {\n"
    "    val masked: ByteArray = byteArrayOf(\n%s\n    )\n"
    "}\n" % (source, body),
    encoding="utf-8",
)
print("BuildSeed.kt written (%s)" % source)
