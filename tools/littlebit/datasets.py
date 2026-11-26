"""
Every dataset Prism can hold, turned into training text.

Prism's dataset importer accepts text, parquet, audio, speech, video and image
files (`com.prism.launcher.datasetcraft`). LittleBit training is language-model
distillation, so the job here is to turn each of those into text the model can
learn from:

  text / parquet   read directly. Conversation records (`messages`,
                   `conversations`), instruction/output pairs and plain prose
                   all become utterances.
  audio / speech   read the sidecar transcript with the same stem
                   (`take-1.wav` -> `take-1.txt`, `.json`, `.csv`). A clip with
                   no transcript carries no language to distil.
  video            the sidecar caption, same rule.
  image            the sidecar caption, then the folder name.

That ordering is the honest one: a media file's pixels or samples are not text,
and inventing text from a file name would train on noise. A dataset with no
usable text is reported as empty rather than silently producing a model that
learned nothing.
"""

from __future__ import annotations

import csv
import json
from dataclasses import dataclass, field
from pathlib import Path
from typing import Iterable, Iterator

TEXT_EXTENSIONS = {
    ".txt", ".text", ".md", ".markdown", ".rst", ".log",
    ".json", ".jsonl", ".ndjson", ".csv", ".tsv", ".parquet", ".arrow",
    ".srt", ".vtt",
}
AUDIO_EXTENSIONS = {
    ".wav", ".wave", ".mp3", ".flac", ".ogg", ".oga", ".opus", ".m4a",
    ".aac", ".aiff", ".aif", ".wma", ".amr",
}
VIDEO_EXTENSIONS = {
    ".mp4", ".mov", ".mkv", ".webm", ".avi", ".m4v", ".mpg", ".mpeg", ".wmv",
}
IMAGE_EXTENSIONS = {
    ".png", ".jpg", ".jpeg", ".webp", ".bmp", ".gif", ".tif", ".tiff",
    ".avif", ".heic",
}
#: Game assets: the meshes AssetCraft and the game-model recipes train on. A mesh is
#: geometry, so what it contributes is its caption, exactly like an image -- never the
#: vertex coordinates, which would teach a language model arithmetic noise.
MESH_EXTENSIONS = {
    ".obj", ".ply", ".stl", ".gltf", ".glb", ".fbx", ".usdz", ".usd",
    ".dae", ".3ds", ".blend", ".glb2",
}
SIDECAR_EXTENSIONS = (".txt", ".md", ".json", ".jsonl", ".csv", ".tsv", ".srt", ".vtt")

#: Every extension the import button offers, in the order it lists them.
ALL_EXTENSIONS = sorted(
    TEXT_EXTENSIONS | AUDIO_EXTENSIONS | VIDEO_EXTENSIONS | IMAGE_EXTENSIONS | MESH_EXTENSIONS
)


@dataclass
class DatasetReport:
    documents: list[str] = field(default_factory=list)
    counts: dict[str, int] = field(default_factory=dict)
    skipped: list[str] = field(default_factory=list)

    @property
    def characters(self) -> int:
        return sum(len(document) for document in self.documents)

    @property
    def kinds(self) -> list[str]:
        return sorted(kind for kind, count in self.counts.items() if count > 0)

    def summary(self) -> str:
        if not self.documents:
            return "No training text found. Media files need a transcript or caption beside them."
        parts = ", ".join(f"{count} {kind}" for kind, count in sorted(self.counts.items()) if count)
        return f"{len(self.documents)} documents ({self.characters:,} characters): {parts}"


def _read_text_file(path: Path) -> list[str]:
    try:
        raw = path.read_text(encoding="utf-8", errors="replace")
    except OSError:
        return []

    suffix = path.suffix.lower()
    if suffix in {".jsonl", ".ndjson"}:
        return [text for line in raw.splitlines() if (text := _record_text(_loads(line)))]

    if suffix == ".json":
        try:
            parsed = json.loads(raw)
        except json.JSONDecodeError:
            return [raw] if raw.strip() else []
        if isinstance(parsed, list):
            return [text for item in parsed if (text := _record_text(item))]
        text = _record_text(parsed)
        return [text] if text else ([raw] if raw.strip() else [])

    if suffix in {".csv", ".tsv"}:
        delimiter = "\t" if suffix == ".tsv" else ","
        rows = csv.reader(raw.splitlines(), delimiter=delimiter)
        try:
            header = next(rows)
        except StopIteration:
            return []
        keys = [h.strip().lower() for h in header]
        text_columns = [
            index for index, key in enumerate(keys)
            if key in {"text", "content", "sentence", "utterance", "transcript", "caption", "output", "answer", "response", "prompt", "instruction", "question"}
        ]
        if not text_columns:
            # No recognisable column: fall back to the widest cell per row, which is
            # where a prose corpus keeps its prose.
            return [
                max(row, key=len).strip()
                for row in rows
                if row and max(row, key=len).strip()
            ]
        documents: list[str] = []
        for row in rows:
            pieces = [row[index].strip() for index in text_columns if index < len(row) and row[index].strip()]
            if pieces:
                documents.append("\n".join(pieces))
        return documents

    if suffix == ".parquet":
        try:
            import pyarrow.parquet as pq
        except ImportError:
            return []
        try:
            table = pq.read_table(path)
        except Exception:
            return []
        documents = []
        for column in table.column_names:
            values = table.column(column).to_pylist()
            for value in values:
                text = _record_text(value)
                if text:
                    documents.append(text)
        return documents

    # Plain prose, subtitles and Markdown.
    if suffix in {".srt", ".vtt"}:
        lines = [
            line.strip() for line in raw.splitlines()
            if line.strip() and not line.strip().isdigit()
            and "-->" not in line and not line.strip().upper().startswith("WEBVTT")
        ]
        return ["\n".join(lines)] if lines else []
    return [raw] if raw.strip() else []


def _loads(line: str):
    try:
        return json.loads(line)
    except json.JSONDecodeError:
        return None


def _record_text(record) -> str:
    """Pulls the language out of one row, in the shapes Prism's datasets use."""
    if record is None:
        return ""
    if isinstance(record, str):
        return record.strip()
    if isinstance(record, (int, float, bool)):
        return ""
    if isinstance(record, list):
        return "\n".join(text for item in record if (text := _record_text(item)))

    if isinstance(record, dict):
        # OpenAI-style chat.
        messages = record.get("messages") or record.get("conversations")
        if isinstance(messages, list):
            turns = []
            for message in messages:
                if isinstance(message, dict):
                    role = str(message.get("role") or message.get("from") or "").strip()
                    content = message.get("content") or message.get("value") or ""
                    if isinstance(content, list):
                        content = " ".join(
                            part.get("text", "") if isinstance(part, dict) else str(part)
                            for part in content
                        )
                    content = str(content).strip()
                    if content:
                        turns.append(f"{role}: {content}" if role else content)
                elif isinstance(message, str):
                    turns.append(message)
            if turns:
                return "\n".join(turns)

        # Instruction tuning.
        instruction = str(record.get("instruction") or record.get("prompt") or record.get("question") or "").strip()
        context = str(record.get("input") or record.get("context") or "").strip()
        answer = str(record.get("output") or record.get("answer") or record.get("response") or record.get("completion") or "").strip()
        if instruction or answer:
            pieces = [instruction, context, answer]
            return "\n".join(piece for piece in pieces if piece)

        for key in ("text", "content", "sentence", "transcript", "caption", "document", "body"):
            value = record.get(key)
            if isinstance(value, str) and value.strip():
                return value.strip()
        return ""
    return ""


def _sidecar_for(media: Path) -> Path | None:
    for extension in SIDECAR_EXTENSIONS:
        candidate = media.with_suffix(extension)
        if candidate.is_file():
            return candidate
    # A caption folder beside the media, as some exporters write it.
    for folder in ("captions", "transcripts", "labels"):
        candidate = media.parent / folder / (media.stem + ".txt")
        if candidate.is_file():
            return candidate
    return None


def collect(directory: str | Path) -> DatasetReport:
    """Reads every dataset type under `directory`, recursively."""
    root = Path(directory)
    report = DatasetReport()
    if not root.is_dir():
        report.skipped.append(f"{root} is not a directory")
        return report

    def note(kind: str) -> None:
        report.counts[kind] = report.counts.get(kind, 0) + 1

    # Captions and transcripts are consumed with their media file. Reading them again as text
    # would weight every captioned clip twice, and a caption beside an untranscribed clip would
    # look like a text dataset of its own.
    used_sidecars: set[Path] = set()
    for media in sorted(root.rglob("*")):
        if media.is_file() and media.suffix.lower() in (
            AUDIO_EXTENSIONS | VIDEO_EXTENSIONS | IMAGE_EXTENSIONS | MESH_EXTENSIONS
        ):
            sidecar = _sidecar_for(media)
            if sidecar is not None:
                used_sidecars.add(sidecar.resolve())

    for path in sorted(root.rglob("*")):
        if path.is_file() and path.resolve() in used_sidecars:
            continue
        if not path.is_file() or path.name.startswith("."):
            continue
        suffix = path.suffix.lower()
        # A sidecar is consumed with its media file, never on its own: otherwise a
        # caption would train twice and a transcript beside an untranscribed clip
        # would look like a text dataset.
        if path.name.endswith(".caption.txt"):
            continue

        if suffix in TEXT_EXTENSIONS:
            documents = _read_text_file(path)
            if documents:
                report.documents.extend(documents)
                note("text" if suffix not in {".parquet", ".arrow"} else "parquet")
            else:
                report.skipped.append(path.name)
        elif suffix in AUDIO_EXTENSIONS:
            sidecar = _sidecar_for(path)
            if sidecar:
                documents = _read_text_file(sidecar)
                if documents:
                    report.documents.extend(documents)
                    note("audio")
            else:
                report.skipped.append(f"{path.name} (no transcript)")
        elif suffix in VIDEO_EXTENSIONS:
            sidecar = _sidecar_for(path)
            if sidecar:
                documents = _read_text_file(sidecar)
                if documents:
                    report.documents.extend(documents)
                    note("video")
            else:
                report.skipped.append(f"{path.name} (no caption)")
        elif suffix in IMAGE_EXTENSIONS:
            sidecar = _sidecar_for(path)
            if sidecar:
                documents = _read_text_file(sidecar)
                if documents:
                    report.documents.extend(documents)
                    note("image")
            else:
                # The folder name is a label, not a caption; only use it when it
                # reads like language rather than `img_0042`.
                label = path.parent.name.replace("_", " ").replace("-", " ").strip()
                if label and not label.lower().startswith(("img", "image", "dsc", "frame")) and any(c.isalpha() for c in label):
                    report.documents.append(label)
                    note("image")
                else:
                    report.skipped.append(f"{path.name} (no caption)")

        elif suffix in MESH_EXTENSIONS:
            sidecar = _sidecar_for(path)
            if sidecar:
                documents = _read_text_file(sidecar)
                if documents:
                    report.documents.extend(documents)
                    note("mesh")
            else:
                report.skipped.append(f"{path.name} (no caption)")

    return report


def records(directory: str | Path) -> Iterator[str]:
    yield from collect(directory).documents


def is_dataset_file(name: str) -> bool:
    return Path(name).suffix.lower() in ALL_EXTENSIONS
