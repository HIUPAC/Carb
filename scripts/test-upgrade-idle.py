import json
from pathlib import Path
import sqlite3
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest


class IdleCheckTest(unittest.TestCase):
    def setUp(self):
        self.temp = TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.dir = Path(self.temp.name)
        self.database = self.dir / "carb.db"
        self.db = sqlite3.connect(self.database)
        self.addCleanup(self.db.close)
        self.db.executescript("""
            PRAGMA journal_mode=WAL;
            CREATE TABLE threads(id TEXT PRIMARY KEY, closed_at INTEGER);
            INSERT INTO threads VALUES ('api',NULL),('codex',NULL),('historic',9000);
            CREATE TABLE events(seq INTEGER PRIMARY KEY,thread_id TEXT,payload TEXT);
            CREATE TABLE provider_history_events(event_seq INTEGER UNIQUE,active INTEGER);
            CREATE TABLE queued_turns(thread_id TEXT,state TEXT);
            CREATE TABLE subagent_runs(parent_thread_id TEXT,item_id TEXT,state TEXT);
        """)

    def event(self, thread, kind, imported=False, **values):
        seq = self.db.execute("INSERT INTO events(thread_id,payload) VALUES(?,?)",
                              (thread,json.dumps({"type":kind, **values}))).lastrowid
        if imported:
            self.db.execute("INSERT INTO provider_history_events VALUES(?,1)", (seq,))

    def report(self, expected, directory=None):
        self.db.commit()
        result = subprocess.run([sys.executable, str(Path(__file__).with_name("check-upgrade-idle.py")),
                                 "--data-dir", str(directory or self.dir)], capture_output=True, text=True, check=False)
        self.assertEqual(result.returncode, {"idle":0,"busy":10,"unknown":20}[expected], result.stdout+result.stderr)
        response = json.loads(result.stdout)
        self.assertEqual(response["status"], expected)
        return response

    def test_turn_identity_and_provider_import(self):
        self.event("api","turn.started",turn={"id":"same"})
        self.event("codex","turn.completed",turnId="same",status="completed")
        self.event("api","turn.completed",turnId="different",status="completed")
        self.event("codex","turn.started",imported=True,turn={"id":"externally-running"})
        self.event("historic","turn.started",turn={"id":"closed"})
        self.assertEqual(self.report("busy")["runningTurns"],1)
        self.event("api","turn.completed",turnId="same",status="interrupted")
        self.event("api","thread.error",message="Restart")
        self.event("api","turn.started",turn={"id":"same"})  # late start echo
        self.report("idle")

    def test_pending_approval_and_input(self):
        self.event("codex","approval.requested",request={"id":"approve"})
        self.event("api","user_input.requested",request={"id":"ask"})
        self.event("api","approval.review.started",review={"id":"review"})
        self.event("api","user_input.resolved",id="ask")
        self.event("api","user_input.requested",request={"id":"ask"})
        result=self.report("busy")
        self.assertEqual([result[k] for k in ["pendingApprovals","pendingInputs","pendingReviews"]],[1,1,1])
        self.event("codex","approval.resolved",id="approve")
        self.event("api","user_input.resolved",id="ask")
        self.event("api","approval.review.completed",review={"id":"review"})
        self.report("idle")

    def test_queue_recovery_and_subagents(self):
        self.db.execute("INSERT INTO queued_turns VALUES ('codex','queued'),('api','dispatching')")
        self.db.execute("INSERT INTO subagent_runs VALUES ('api','job','running')")
        r=self.report("busy")
        self.assertEqual([r[k] for k in ["queuedTurns","dispatchingTurns","activeSubagents"]],[1,1,1])
        self.db.execute("UPDATE subagent_runs SET state='completed'")
        self.db.execute("UPDATE queued_turns SET state='queued'")
        self.assertEqual(self.report("busy")["queuedTurns"],2)
        self.db.execute("DELETE FROM queued_turns")
        self.report("idle")

    def test_fail_closed(self):
        self.report("unknown",self.dir / "does-not-exist")
        self.assertFalse((self.dir / "does-not-exist").exists())
        self.event("api","turn.started",turn={})
        self.report("unknown")
        self.db.execute("DROP TABLE events")
        self.report("unknown")


if __name__ == "__main__":
    unittest.main()
