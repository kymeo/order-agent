"""Entry point for `uv run --project eval python eval/run_all.py`."""

from __future__ import annotations

import sys

from order_agent_eval.cli import main

if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
