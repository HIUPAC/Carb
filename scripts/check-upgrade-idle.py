"""Read Carb's local activity before an external Windows maintenance restart."""

import argparse
import json
import os
from pathlib import Path
import sqlite3
import sys
import time


def data_directory():
    for name in ("CARB_DESKTOP_DATA_DIR", "CARB_DATA_DIR", "HARNESS_DESKTOP_DATA_DIR"):
        value = os.environ.get(name)
        if value and Path(value).is_absolute():
            return Path(value)
    return Path(os.environ.get("APPDATA", Path.home() / "AppData" / "Roaming")) / "CarbData"


def check(directory):
    database = directory / "carb.db"
    if not database.exists():
        database = directory / "harness.db"
    deadline = time.monotonic() + 15
    connection = sqlite3.connect(database.resolve().as_uri() + "?mode=ro", uri=True, timeout=2)
    try:
        connection.set_progress_handler(lambda: int(time.monotonic() >= deadline), 10000)
        connection.execute("PRAGMA query_only = ON")
        connection.execute("BEGIN")
        tables = {row[0] for row in connection.execute("SELECT name FROM sqlite_master WHERE type='table'")}
        if not {"threads", "events", "provider_history_events", "queued_turns"} <= tables:
            raise ValueError("Unsupported Carb activity schema")
        # Only events originating in Carb can refer to work its shutdown would stop.
        # A read-only discovery import may mirror a turn active in a different client.
        rows = connection.execute("""
            SELECT e.thread_id, json_extract(e.payload,'$.type') AS kind,
                CASE json_extract(e.payload,'$.type')
                  WHEN 'turn.started' THEN json_extract(e.payload,'$.turn.id')
                  WHEN 'turn.completed' THEN json_extract(e.payload,'$.turnId')
                  WHEN 'approval.requested' THEN json_extract(e.payload,'$.request.id')
                  WHEN 'user_input.requested' THEN json_extract(e.payload,'$.request.id')
                  WHEN 'approval.review.started' THEN json_extract(e.payload,'$.review.id')
                  WHEN 'approval.review.completed' THEN json_extract(e.payload,'$.review.id')
                  ELSE json_extract(e.payload,'$.id') END
              FROM events e JOIN threads t ON t.id=e.thread_id
              WHERE t.closed_at IS NULL AND NOT EXISTS (
                SELECT 1 FROM provider_history_events p WHERE p.event_seq=e.seq
              ) AND kind IN (
                'turn.started','turn.completed','approval.requested','approval.resolved',
                'user_input.requested','user_input.resolved','approval.review.started','approval.review.completed'
              ) ORDER BY e.seq
        """)
        running, finished, approvals, inputs, reviews = set(), set(), set(), set(), set()
        for thread, kind, identity in rows:
            if not isinstance(identity, str) or not identity:
                raise ValueError("Incomplete Carb activity record")
            key = (thread, identity)
            if kind == "turn.started":
                if key not in finished:
                    running.add(key)
            elif kind == "turn.completed":
                finished.add(key)
                running.discard(key)
            elif kind == "approval.requested":
                approvals.add(key)
            elif kind == "approval.resolved":
                approvals.discard(key)
            elif kind == "user_input.requested":
                inputs.add(key)
            elif kind == "user_input.resolved":
                inputs.discard(key)
            elif kind == "approval.review.started":
                reviews.add(key)
            elif kind == "approval.review.completed":
                reviews.discard(key)

        counts = {"runningTurns": len(running), "pendingApprovals": len(approvals),
                  "pendingInputs": len(inputs), "pendingReviews": len(reviews),
                  "queuedTurns": 0, "dispatchingTurns": 0, "activeSubagents": 0}
        for state, count in connection.execute("""
            SELECT q.state, count(*) FROM queued_turns q JOIN threads t ON t.id=q.thread_id
            WHERE t.closed_at IS NULL GROUP BY q.state
        """):
            if state not in ("queued", "dispatching"):
                raise ValueError("Unknown Carb queue state")
            counts["queuedTurns" if state == "queued" else "dispatchingTurns"] = count
        subagents = set()
        if "subagent_runs" in tables:
            subagents.update(connection.execute("""
                SELECT parent_thread_id,item_id FROM subagent_runs WHERE state IN ('running','waiting_for_approval')
            """))
        if "recovery_lifecycles" in tables:
            subagents.update(connection.execute("""
                SELECT r.thread_id,json_extract(r.payload,'$.item.id') FROM recovery_lifecycles r
                WHERE r.started_seq IS NOT NULL AND r.terminal_seq IS NULL
                  AND r.event_type IN ('item.started','item.completed')
                  AND json_extract(r.payload,'$.item.subagent.state')='running'
                  AND NOT EXISTS (SELECT 1 FROM provider_history_events h WHERE h.event_seq=r.started_seq)
            """))
        counts["activeSubagents"] = len(subagents)
        return {"status": "busy" if any(counts.values()) else "idle", **counts}
    finally:
        connection.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--data-dir", type=Path, default=data_directory(), help="Carb profile containing carb.db")
    args = parser.parse_args()
    try:
        result = check(args.data_dir)
    except (sqlite3.Error, ValueError, OSError):
        result = {"status": "unknown", "reason": "Cannot verify local Carb activity"}
    print(json.dumps(result, separators=(",", ":")))
    return {"idle": 0, "busy": 10, "unknown": 20}[result["status"]]


if __name__ == "__main__":
    sys.exit(main())
