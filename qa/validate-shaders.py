"""Compile/link the exact native GLES shaders when glslangValidator is available."""
from pathlib import Path
import re, subprocess, tempfile

source = Path(__file__).resolve().parents[1] / "телефон/src/main/kotlin/SceneView.kt"
shaders = dict(re.findall(r'val (vs|fs)=shader\(GL_[A-Z_]+_SHADER,"""(.*?)"""\.trimIndent\(\)\)', source.read_text(), re.S))
assert shaders.keys() == {"vs", "fs"}, "Expected vertex and fragment shaders"
with tempfile.TemporaryDirectory(prefix="artifact-shaders-") as work:
    paths = []
    for key, suffix in (("vs", "vert"), ("fs", "frag")):
        path = Path(work) / ("viewer." + suffix)
        path.write_text(shaders[key].strip() + "\n")
        paths.append(str(path))
    subprocess.run(["glslangValidator", "-l", *paths], check=True)
print("Native GLES vertex/fragment shader compile and link PASS")
