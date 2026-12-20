from __future__ import annotations

import json
from collections.abc import Sequence
from dataclasses import dataclass, fields
from enum import StrEnum
from pathlib import Path


class Tables(StrEnum):
    ALL = "ALL"
    HOST_ONLY = "HOST_ONLY"
    SERVICE_ONLY = "SERVICE_ONLY"
    NONE = "NONE"


class Collector(StrEnum):
    DEFAULT = "DEFAULT"
    SERIAL = "SERIAL"
    G1 = "G1"
    PARALLEL = "PARALLEL"


class Entry:
    KEYS = {"generated": "synthetic"}

    def to_json(self) -> dict:
        values = {field.name: getattr(self, field.name) for field in fields(self)}
        return {self.key(name): self.json_value(value) for name, value in values.items() if value is not None}

    @classmethod
    def key(cls, field_name: str) -> str:
        head, *rest = field_name.split("_")
        in_camel_case = head + "".join(word.capitalize() for word in rest)

        return cls.KEYS.get(field_name, in_camel_case)

    @classmethod
    def json_value(cls, value):
        if isinstance(value, (list, tuple)):
            return [cls.json_value(item) for item in value]
        if isinstance(value, Entry):
            return value.to_json()
        return value


@dataclass(frozen=True)
class Grid(Entry):
    workloads: Sequence[Workload]
    max_heap_mb: Sequence[int]
    hosts: Sequence[int] | None = None
    allocation_policies: Sequence[Policy] | None = None
    failure_models: Sequence[FailureModel] | None = None
    checkpoint_models: Sequence[Checkpoint] | None = None
    export_interval_minutes: Sequence[int] | None = None
    tables: Sequence[Tables] | None = None
    sample_fractions: Sequence[float] | None = None
    seeds: Sequence[int] | None = None
    collectors: Sequence[Collector] | None = None
    point_timeout_minutes: int | None = None
    repeats: int | None = None

    def text(self) -> str:
        return json.dumps(self.to_json(), indent=2) + "\n"

    def write(self, file: Path) -> Path:
        file.parent.mkdir(parents=True, exist_ok=True)
        file.write_text(self.text())
        return file

    def stored_traces(self) -> list[str]:
        return [workload.path for workload in self.workloads if workload.path is not None]


@dataclass(frozen=True)
class Workload(Entry):
    name: str
    path: str | None = None
    efficient: bool | None = None
    hosts: Sequence[int] | None = None
    generated: Synthetic | None = None

    @classmethod
    def stored(cls, name: str, path: str, *, hosts: Sequence[int] | None = None, efficient: bool | None = None) -> Workload:
        return cls(name, path=path, efficient=efficient, hosts=hosts)

    @classmethod
    def synthetic(cls, name: str, *, hosts: Sequence[int] | None = None, **properties) -> Workload:
        return cls(name, hosts=hosts, generated=Synthetic(**properties))


@dataclass(frozen=True)
class Synthetic(Entry):
    tasks: Sequence[int]
    fragments: Sequence[int] | None = None
    fragments_per_task: Sequence[int] | None = None
    task_minutes: Sequence[int] | None = None
    tasks_at_once: Sequence[int] | None = None
    cores: Sequence[int] | None = None
    steady: Sequence[bool] | None = None
    staggered: Sequence[bool] | None = None
    gpu: Sequence[bool] | None = None
    efficient: Sequence[bool] | None = None


@dataclass(frozen=True)
class FailureModel(Entry):
    name: str
    spec: dict

    @classmethod
    def none(cls, name: str = "nofail") -> FailureModel:
        return cls(name, {"type": "none"})

    @classmethod
    def prefab(cls, prefab_name: str, name: str | None = None) -> FailureModel:
        return cls(name or prefab_name, {"type": "prefab", "prefabName": prefab_name})


@dataclass(frozen=True)
class Policy(Entry):
    name: str
    spec: dict

    @classmethod
    def prefab(cls, prefab_name: str, name: str) -> Policy:
        return cls(name, {"type": "prefab", "prefabName": prefab_name})


@dataclass(frozen=True)
class Checkpoint(Entry):
    name: str
    spec: dict | None = None

    @classmethod
    def none(cls, name: str = "nockpt") -> Checkpoint:
        return cls(name)

    @classmethod
    def every(cls, interval: str, duration: str, name: str) -> Checkpoint:
        return cls(name, {"interval": interval, "duration": duration})
