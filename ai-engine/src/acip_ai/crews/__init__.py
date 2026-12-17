"""Crews CrewAI du worker. Les statistiques d'usage de CrewAI sont coupées avant tout import : rien ne sort du PC."""

import os

for _variable in ("CREWAI_DISABLE_TELEMETRY", "CREWAI_DISABLE_TRACKING", "OTEL_SDK_DISABLED"):
    os.environ.setdefault(_variable, "true")
os.environ.setdefault("CREWAI_TRACING_ENABLED", "false")
