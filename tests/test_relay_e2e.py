"""End to end: the relay between a phone and the two fakes, on 127.0.0.1."""
import json
import os
import sys
import threading
import time
import unittest
import uuid
import zlib
import base64

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from harness import Stack, until  # noqa: E402


class Base(unittest.TestCase):
    enabled = None
    options = {}

    @classmethod
    def setUpClass(cls):
        cls.stack = Stack(**cls.options)
        cls.stack.ready()

    @classmethod
    def tearDownClass(cls):
        cls.stack.close()

    def setUp(self):
        self.s = self.stack
        self.s.cloud.faults.clear()
        self.s.cloud.hold = None

    def tearDown(self):
        self.assertEqual(self.s.cloud.problems, [])
        self.assertIsNone(self.s.process.poll(), self.s.logs())


class Orders(Base):
    def test_state_order_and_what_the_reads_show(self):
        state = self.s.state()
        self.assertEqual(state["battery"], 87)
        self.assertEqual([r["name"] for r in state["rooms"]], ["Kitchen", "Living room"])
        self.assertEqual(state["plans"], [
            {"id": 1, "name": "Kitchen only", "rooms": [3], "own": True, "steps": None},
            {"id": 1785800001, "name": "Quick", "rooms": [3, 4], "own": False, "steps": state["plans"][1]["steps"]}])
        self.assertEqual(state["schedules"][0]["plan"], 1785800001)
        self.assertEqual(state["schedules"][0]["days"], [1, 3, 5])
        self.assertEqual(self.s.do("clean_rooms", rooms=[3, 4], suction=3), {"result": "done"})
        action = self.s.cloud.orders()[-1][1]["params"]
        self.assertEqual((action["siid"], action["aiid"], action["in"]), (2, 16, ["3,4"]))
        state = self.s.state()
        self.assertEqual((state["activity"], state["suction"]), ("cleaning", 3))
        for action, args, activity in [("pause", {}, "paused"), ("resume", {}, "cleaning"), ("stop", {}, "idle"),
                                       ("run_plan", {"plan": 1}, "cleaning"), ("dock", {}, "returning"),
                                       ("stop", {}, "idle"),
                                       ("run_plan", {"plan": 1785800001}, "cleaning"), ("dock", {}, "returning")]:
            self.assertEqual(self.s.do(action, **args), {"result": "done"}, action)
            self.assertEqual(self.s.state()["activity"], activity, action)
        self.assertEqual(self.s.do("locate"), {"result": "done"})
        self.assertEqual(self.s.do("set", name="volume", value=20), {"result": "done"})
        self.assertEqual(self.s.do("set", name="child_lock", value=True), {"result": "done"})
        self.assertEqual(self.s.do("schedule_on", schedule=1785851231, on=False), {"result": "done"})
        self.assertFalse(self.s.state()["schedules"][0]["on"])
        # Asked again it stays off, and the robot is not told twice.
        told = len(self.s.cloud.orders())
        self.assertEqual(self.s.do("schedule_on", schedule=1785851231, on=False), {"result": "done"})
        self.assertEqual(len(self.s.cloud.orders()), told)
        self.assertFalse(self.s.state()["schedules"][0]["on"])
        self.assertEqual(self.s.do("stop"), {"result": "done"})
        self.assertEqual(self.s.do("dry_mop"), {"result": "done"})
        self.assertEqual(self.s.do("stop_station"), {"result": "done"})
        self.assertEqual(self.s.do("stop_station"), {"result": "refused", "reason": "nothing_running"})

    def test_repeated_id_runs_once(self):
        order, before = str(uuid.uuid4()), len(self.s.cloud.orders())
        first = self.s.do("locate", order_id=order)
        self.assertEqual(self.s.do("locate", order_id=order), first)
        self.assertEqual(self.s.do("start", order_id=order), {"result": "refused", "reason": "id_reused"})
        self.assertEqual(len(self.s.cloud.orders()), before + 1)

    def test_two_phones_at_once(self):
        other = self.s.pair("second")
        before, order = len(self.s.cloud.orders()), str(uuid.uuid4())
        self.s.cloud.hold = threading.Event()
        threads = [self.s.in_thread("locate", order_id=order), self.s.in_thread("locate", order_id=order, secret=other),
                   self.s.in_thread("set", name="volume", value=33, secret=other)]
        time.sleep(0.2)
        self.assertEqual(self.s.state(secret=other)["battery"] > 0, True)  # not blocked by the order
        self.s.cloud.hold.set()
        for thread, result in threads:
            thread.join(15)
            self.assertEqual(result, [{"result": "done"}])
        self.assertEqual(len(self.s.cloud.orders()), before + 2)

    def test_long_poll(self):
        version = self.s.state()["version"]
        started = time.monotonic()
        self.assertEqual(self.s.state("?after=%d&wait=1" % (version + 7))["version"], version)
        self.assertLess(time.monotonic() - started, 0.5)
        result = []
        thread = threading.Thread(target=lambda: result.append(self.s.state("?after=%d&wait=20" % version)))
        thread.start()
        time.sleep(0.1)
        self.s.robot.values[3, 1] = 42
        self.s.do("locate")
        thread.join(10)
        self.assertEqual(result[0]["battery"], 42)
        self.s.robot.values[3, 1] = 87

    def test_map(self):
        status, body, headers = self.s.request("GET", "/v1/map")
        self.assertEqual(status, 200, self.s.logs())
        self.assertEqual([r["name"] for r in body["rooms"]], ["Kitchen", "Living room"])
        self.assertEqual(len(zlib.decompress(base64.b64decode(body["cells"]))), body["width"] * body["height"])
        status, _, _ = self.s.request("GET", "/v1/map", headers={"If-None-Match": headers["ETag"]})
        self.assertEqual(status, 304)

    def test_health_says_nothing_else(self):
        self.assertEqual(self.s.request("GET", "/v1/health", headers={"Authorization": ""})[:2], (200, {"ok": True}))

    def test_live_map_moves(self):
        def x(index, position):
            self.s.cloud.position = position
            self.s.robot.values[10, 1] = json.dumps({"index": index, "obj_name": "1111111111/222/0"})
            self.s.do("locate")
            self.s.state("?wait=0")
            deadline = time.monotonic() + 8
            while time.monotonic() < deadline:
                seen = self.s.request("GET", "/v1/map")[1]["robot"]["x"]
                if seen == position:
                    break
                time.sleep(0.1)
            return seen
        # The name is always the same: only the index says that there is a newer one.
        self.assertEqual(x(100, 111), 111)
        self.assertEqual(x(101, 222), 222)
        asked = len(self.s.cloud.objects)
        self.s.request("GET", "/v1/map")
        self.assertEqual(len(self.s.cloud.objects), asked)
        self.assertEqual(self.s.cloud.objects[-1], "1111111111/222/0")
        self.s.robot.values[2, 6] = 763
        self.s.do("locate")
        time.sleep(0.5)
        self.assertEqual(self.s.state()["area_m2"], 8)


class Failures(Base):
    def order(self, fault, **args):
        self.s.cloud.faults.append(fault)
        before = len(self.s.cloud.orders())
        order = str(uuid.uuid4())
        action = args.pop("action", "locate")
        answer = self.s.do(action, order_id=order, **args)
        self.assertEqual(self.s.do(action, order_id=order, **args), answer)  # never again
        return answer, len(self.s.cloud.orders()) - before

    def test_connection_lost_after_and_before_execution(self):
        self.assertEqual(self.order("drop_after"), ({"result": "unsure", "reason": "connection_lost"}, 1))
        self.assertEqual(self.order("drop_before"), ({"result": "unsure", "reason": "connection_lost"}, 0))
        self.assertEqual(self.order("http500"), ({"result": "unsure", "reason": "http_500"}, 0))
        self.assertEqual(self.order("garbage"), ({"result": "unsure", "reason": "unreadable_answer"}, 0))
        self.assertEqual(self.order("refuse"), ({"result": "refused", "reason": "robot_code_-4004"}, 0))


class Timeouts(Base):
    def test_timeout_after_execution_is_told_by_the_state(self):
        self.s.cloud.faults.append("slow_after")
        order = str(uuid.uuid4())
        self.assertEqual(self.s.do("start", order_id=order), {"result": "done"})
        self.assertEqual(len(self.s.cloud.orders()), 1)
        self.assertIn("start: done", self.s.logs())

    def test_timeout_before_execution_is_unsure(self):
        self.s.cloud.faults.append("slow_before")
        self.assertEqual(self.s.do("set", name="water", value=3), {"result": "unsure", "reason": "timeout"})


class Renewal(Base):
    def test_401_renews_the_session_and_sends_once_more(self):
        self.s.cloud.faults.append("unauthorized")
        before = len(self.s.cloud.orders())
        old = self.s.cloud.service_token
        self.assertEqual(self.s.do("locate"), {"result": "done"})
        self.assertEqual(len(self.s.cloud.orders()), before + 1)
        self.assertNotEqual(self.s.cloud.service_token, old)
        with open(os.path.join(self.s.dir, "session.json")) as f:
            saved = json.load(f)
        self.assertEqual(saved["serviceToken"], self.s.cloud.service_token)
        self.assertEqual(os.stat(os.path.join(self.s.dir, "session.json")).st_mode & 0o777, 0o600)
        # Refused twice: given up, not executed.
        self.s.cloud.faults += ["unauthorized", "unauthorized"]
        self.assertEqual(self.s.do("locate"), {"result": "refused", "reason": "session_expired"})
        self.assertEqual(len(self.s.cloud.orders()), before + 1)


class Killed(Base):
    def test_killed_between_saving_and_sending(self):
        self.s.cloud.hold = threading.Event()
        first, second = str(uuid.uuid4()), str(uuid.uuid4())
        self.s.in_thread("locate", order_id=first)
        time.sleep(0.3)
        self.s.in_thread("set", order_id=second, name="volume", value=11)  # saved, waiting its turn
        path = os.path.join(self.s.dir, "orders.json")

        def saved():
            with open(path) as f:
                return second in f.read()

        until(lambda: os.path.exists(path) and saved(), what="the journal")
        self.s.kill()
        self.s.cloud.hold.set()
        time.sleep(0.3)
        self.s.cloud.hold = None
        sent = len(self.s.cloud.orders())
        self.s.start()
        for order, action, args in [(first, "locate", {}), (second, "set", {"name": "volume", "value": 11})]:
            self.assertEqual(self.s.do(action, order_id=order, **args), {"result": "unsure", "reason": "interrupted"})
        self.assertEqual(len(self.s.cloud.orders()), sent)
        self.assertNotEqual(self.s.robot.values[4, 2], 11)


class Offline(unittest.TestCase):
    def test_only_proven_orders_and_a_broken_journal(self):
        stack = Stack(enabled=None)
        try:
            self.assertEqual(stack.ready()["can"], ["locate"])
            self.assertEqual(stack.do("start"), {"result": "refused", "reason": "not_enabled"})
            self.assertEqual(stack.cloud.orders(), [])
            stack.kill()
            with open(os.path.join(stack.dir, "orders.json"), "w") as f:
                f.write("{broken")
            with self.assertRaises(RuntimeError):
                stack.start()
        finally:
            stack.close()


class Saving(unittest.TestCase):
    STEP = {"rooms": [4, 3], "mode": 3, "suction": 3, "water": 1, "times": 1, "path": 2, "dust": True, "wash": True}
    WHOLE = {"rooms": [], "mode": 1, "suction": 2, "water": 2, "times": 2, "path": 1, "dust": False, "wash": False}

    @classmethod
    def setUpClass(cls):
        cls.s = Stack()
        cls.s.ready()

    @classmethod
    def tearDownClass(cls):
        cls.s.close()

    def plan(self, name):
        return next((p for p in self.s.state()["plans"] if p["name"] == name), None)

    def steps(self, name):
        until(lambda: self.plan(name) and self.plan(name)["steps"], 10, "the steps of " + name)
        return self.plan(name)["steps"]

    def test_plans(self):
        self.assertEqual(self.steps("Quick"), [self.STEP])
        made = {"plan": 0, "name": 'Día "largo"', "steps": [self.WHOLE, self.STEP]}
        self.assertEqual(self.s.do("plan_save", **made), {"result": "done"})
        self.assertEqual(self.steps(made["name"]), made["steps"])
        new = self.plan(made["name"])["id"]
        self.assertEqual(self.s.do("plan_save", plan=new, name="Short", steps=[self.STEP]), {"result": "done"})
        self.assertEqual(self.steps("Short"), [self.STEP])
        # Only the steps change: the name and the rooms say nothing about it.
        quiet = dict(self.STEP, suction=1)
        self.assertEqual(self.s.do("plan_save", plan=new, name="Short", steps=[quiet]), {"result": "done"})
        until(lambda: self.plan("Short")["steps"] == [quiet], 10, "the new steps")
        self.assertEqual(self.s.do("plan_delete", plan=1785800001), {"result": "refused", "reason": "plan_in_use"})
        for n in range(3):
            self.assertEqual(self.s.do("plan_save", plan=0, name="P%d" % n, steps=[self.WHOLE]), {"result": "done"})
        self.assertEqual(self.s.do("plan_save", plan=0, name="Six", steps=[self.WHOLE]),
                         {"result": "refused", "reason": "too_many"})
        self.assertEqual(self.s.do("plan_delete", plan=new), {"result": "done"})
        self.assertIsNone(self.plan("Short"))

    def test_schedules(self):
        new = {"schedule": 0, "plan": 1785800001, "days": [1, 7], "hour": 23, "minute": 59, "repeat": True, "on": False}
        self.assertEqual(self.s.do("schedule_save", **new), {"result": "done"})
        made = [x for x in self.s.state()["schedules"] if x["id"] != 1785851231]
        self.assertEqual(made, [{"id": made[0]["id"], "on": False, "days": [1, 7], "repeat": True, "hour": 23,
                                 "minute": 59, "plan": 1785800001}])
        self.assertEqual(self.s.do("schedule_save", **new), {"result": "refused", "reason": "same_time"})
        change = dict(new, schedule=made[0]["id"], hour=0, days=[2], on=True)
        self.assertEqual(self.s.do("schedule_save", **change), {"result": "done"})
        self.assertEqual(self.s.do("schedule_delete", schedule=made[0]["id"]), {"result": "done"})
        self.assertEqual([x["id"] for x in self.s.state()["schedules"]], [1785851231])

    def test_what_is_not_a_plan_or_a_schedule(self):
        told = len(self.s.cloud.orders())
        plan = {"action": "plan_save", "plan": 0, "name": "X", "steps": [self.STEP]}
        when = {"action": "schedule_save", "schedule": 0, "plan": 1785800001, "days": [1], "hour": 9, "minute": 0,
                "repeat": True, "on": True}
        bad = [dict(plan, name=""), dict(plan, name="  "), dict(plan, name="x" * 22), dict(plan, name="a\nb"), dict(plan, name=5),
               dict(plan, steps=[]), dict(plan, steps=[self.STEP] * 6), dict(plan, steps={}), dict(plan, steps=[5]),
               dict(plan, steps=[dict(self.STEP, rooms=[99])]), dict(plan, steps=[dict(self.STEP, rooms=[3, 3])]),
               dict(plan, steps=[dict(self.STEP, more=1)]), dict(plan, steps=[dict(self.STEP, mode=5)]),
               dict(plan, steps=[dict(self.STEP, dust=1)]), dict(plan, plan=77), dict(plan, plan=-1), dict(plan, plan=1),
               {k: v for k, v in plan.items() if k != "plan"}, {"action": "plan_delete", "plan": 77},
               {"action": "plan_delete", "plan": 1}, {"action": "schedule_delete", "schedule": 77},
               dict(when, days=[]), dict(when, days=[8]), dict(when, days=[1, 1]), dict(when, hour=24), dict(when, minute=60),
               dict(when, plan=77), dict(when, schedule=77), dict(when, on=1), {k: v for k, v in when.items() if k != "repeat"}]
        for body in bad:
            status, _, _ = self.s.request("POST", "/v1/do", dict(body, id=str(uuid.uuid4())))
            self.assertEqual(status, 400, str(body)[:120])
        self.assertEqual(len(self.s.cloud.orders()), told)


class OneAtATime(unittest.TestCase):
    BEGIN = [("start", {}), ("clean_rooms", {"rooms": [3]}), ("run_plan", {"plan": 1785800001}), ("run_plan", {"plan": 1}),
             ("empty_dust", {}), ("wash_mop", {}), ("dry_mop", {})]

    def setUp(self):
        self.s = Stack()
        self.addCleanup(self.s.close)
        self.s.ready()

    def test_nothing_begins_while_something_runs(self):
        for way_in, way_out in (("start", ["stop"]), ("start", ["pause"]), ("dock", ["stop"]), ("dry_mop", ["stop_station"]),
                                ("wash_mop", ["stop_station"])):
            self.assertEqual(self.s.do(way_in), {"result": "done"}, way_in)
            if way_out == ["pause"]:
                self.assertEqual(self.s.do("pause"), {"result": "done"})
                way_out = ["stop"]
            told = len(self.s.cloud.orders())
            for action, args in self.BEGIN:
                self.assertEqual(self.s.do(action, **args), {"result": "refused", "reason": "robot_busy"}, (way_in, action))
            self.assertEqual(len(self.s.cloud.orders()), told)
            for action in way_out:
                self.assertEqual(self.s.do(action), {"result": "done"}, (way_in, action))

    def test_charging_or_at_the_base_with_a_cleaning_half_done(self):
        for status, text in ((3, "break_charging"), (7, "going_to_wash")):
            self.s.robot.values[2, 2] = status
            until(lambda: self.s.state()["statusText"] == text, 15, text)
            told = len(self.s.cloud.orders())
            for action, args in self.BEGIN:
                self.assertEqual(self.s.do(action, **args), {"result": "refused", "reason": "robot_busy"}, (status, action))
            self.assertEqual(self.s.do("stop"), {"result": "done"})
            self.assertEqual(len(self.s.cloud.orders()), told + 1)
            until(lambda: self.s.state()["activity"] == "idle", 10, "idle")

    def test_two_phones_at_the_same_moment(self):
        waits = [self.s.in_thread(action, **args) for action, args in (("start", {}), ("clean_rooms", {"rooms": [3]}))]
        for thread, _ in waits:
            thread.join(20)
        answers = sorted(str(result[0]) for _, result in waits)
        self.assertEqual(answers, ["{'result': 'done'}", "{'result': 'refused', 'reason': 'robot_busy'}"])


class News(unittest.TestCase):
    def setUp(self):
        self.s = Stack(extra=["--brisk"])
        self.addCleanup(self.s.close)
        self.s.ready()
        self.v = self.s.robot.values
        self.reading()

    def reading(self):
        """A whole reading of the robot that begins after now, and the one after it has begun."""
        at = self.s.robot.reads
        until(lambda: self.s.state() and self.s.robot.reads >= at + 3, 40, "a reading")

    def news(self, after=0):
        status, body, _ = self.s.request("GET", "/v1/news?after=%d" % after)
        self.assertEqual(status, 200)
        return body

    def kinds(self, after=0):
        return [(n["kind"], n["value"]) for n in self.news(after)["news"]]

    def test_a_cleaning_that_ends(self):
        self.assertEqual(self.news(), {"last": 0, "busy": False, "news": []})
        self.assertEqual(self.s.do("start"), {"result": "done"})
        self.v[2, 6], self.v[2, 7] = 4180, 3000
        self.reading()
        self.assertTrue(self.news()["busy"])
        for middle in (7, 3, 4):  # washing the mop and recharging are not the end
            self.v[2, 2] = middle
            self.reading()
            self.assertEqual(self.kinds(), [])
        self.v[2, 2], self.v[2, 6], self.v[2, 7] = 6, 0, 0
        until(lambda: self.s.state() and self.kinds(), 15, "the end")
        n = self.news()["news"][0]
        self.assertEqual((n["kind"], n["value"], n["minutes"]), ("finished", 42, 50))
        self.assertLess(abs(n["at"] - time.time()), 20)
        self.assertEqual(self.news(n["id"])["news"], [])
        self.assertFalse(self.news()["busy"])

    def test_one_that_is_stopped_did_not_finish(self):
        self.assertEqual(self.s.do("start"), {"result": "done"})
        self.v[2, 6], self.v[2, 7] = 4180, 3000
        self.reading()
        self.assertEqual(self.s.do("stop"), {"result": "done"})
        until(lambda: self.s.state() and not self.news()["busy"], 15, "the end")
        self.assertEqual(self.kinds(), [])

    def test_trouble_is_told_once(self):
        self.v[2, 66], self.v[2, 98], self.v[2, 97], self.v[19, 1] = '{"ts":1,"fault":[210005]}', 1, 1, 4
        until(lambda: self.s.state() and len(self.kinds()) == 4, 15, "four troubles")
        self.assertEqual(sorted(self.kinds()), [("dust_bag", 0), ("error", 210005), ("water_empty", 0), ("water_full", 0)])
        self.v[2, 66], self.v[2, 98] = '{"ts":1,"fault":[0]}', 0
        self.reading()
        self.v[2, 66], self.v[2, 98] = '{"ts":1,"fault":[210005]}', 1
        self.reading()
        self.assertEqual(len(self.kinds()), 4)
        ids = [n["id"] for n in self.news()["news"]]
        self.assertEqual(ids, sorted(set(ids)))

    def test_what_was_there_before_is_not_news(self):
        self.s.kill()
        self.v[2, 98], self.v[2, 2] = 1, 4
        self.s.start()
        self.s.ready()
        self.reading()
        self.assertEqual(self.kinds(), [])
        self.assertTrue(self.news()["busy"])

    def test_a_schedule_starts(self):
        now = time.localtime()
        order = {"id": [5, 6], "on": [1, 1], "week": [255, 255], "clean_conf": [{"mode": 7, "cid": 1785800001}, {"mode": 7, "cid": 9}],
                 "time": [now.tm_hour * 256 + now.tm_min, (now.tm_hour + 12) % 24 * 256]}
        self.v[2, 19] = json.dumps(order)
        self.reading()
        self.v[2, 2] = 4
        until(lambda: self.s.state() and self.kinds(), 15, "the start")
        self.assertEqual(self.kinds(), [("scheduled", 1785800001)])
        self.assertEqual(self.news()["news"][0]["name"], "Quick")

    def test_started_by_hand_is_no_schedule(self):
        self.v[2, 2] = 4
        self.reading()
        self.assertEqual(self.kinds(), [])

    def test_bad_questions(self):
        self.assertEqual(self.s.request("GET", "/v1/news?after=x")[0], 400)
        self.assertEqual(self.s.request("POST", "/v1/news", {})[0], 405)
        self.assertEqual(self.s.request("GET", "/v1/news", auth=False)[0], 401)


class Silence(unittest.TestCase):
    def test_a_short_silence_is_not_offline_and_a_long_one_is(self):
        stack = Stack()
        try:
            stack.ready()
            stack.robot_server.silent = True
            started, seen = time.monotonic(), []
            while time.monotonic() - started < 30:
                online = stack.state()["online"]
                seen.append((time.monotonic() - started, online))
                if not online:
                    break
                time.sleep(0.2)
            self.assertFalse(seen[-1][1], "a robot that is gone has to be told")
            self.assertGreater(seen[-1][0], 9)
            stack.robot_server.silent = False
            until(lambda: stack.state()["online"], 15, "the robot being back")
        finally:
            stack.close()


if __name__ == "__main__":
    unittest.main()
