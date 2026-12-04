import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

try:
    from streamlit.testing.v1 import AppTest
except ModuleNotFoundError:
    AppTest = None


@unittest.skipIf(AppTest is None, "Streamlit is an optional UI dependency for the CLI")
class AppTests(unittest.TestCase):
    def test_empty_database_can_load_demo_and_open_regression(self):
        app_file = Path(__file__).resolve().parents[1] / "app.py"
        with tempfile.TemporaryDirectory() as temp, patch.dict(os.environ, {"RAG_EVAL_DB": str(Path(temp) / "runs.sqlite3")}):
            app = AppTest.from_file(str(app_file), default_timeout=25).run()
            self.assertFalse(app.exception)
            app.button(key="load_demo").click().run()
            self.assertFalse(app.exception)
            self.assertEqual(len(app.metric), 5)
            app.selectbox(key="changes").select("regression").run()
            self.assertFalse(app.exception)
            self.assertEqual(app.selectbox(key="case").value, "para-billing-expensive")
            self.assertTrue(any("证据排名退步" in item.value for item in app.caption))

    def test_local_runs_can_be_created_and_compared_from_the_sidebar(self):
        app_file = Path(__file__).resolve().parents[1] / "app.py"
        with tempfile.TemporaryDirectory() as temp, patch.dict(os.environ, {"RAG_EVAL_DB": str(Path(temp) / "runs.sqlite3")}):
            app = AppTest.from_file(str(app_file), default_timeout=25).run()
            app.selectbox(key="title_weight").select(1)
            app.button(key="run_local").click().run()
            self.assertFalse(app.exception)
            self.assertEqual(len(app.metric), 4)
            app.selectbox(key="local_context").select("last-user")
            app.button(key="run_local").click().run()
            self.assertFalse(app.exception)
            self.assertTrue(any("共同完成 44 道题" in item.value for item in app.caption))
            self.assertTrue(any("题型" in frame.value.columns for frame in app.dataframe))
            app.selectbox(key="changes").select("regression").run()
            self.assertFalse(app.exception)
            self.assertEqual(app.selectbox(key="case").value, "fu-ticket-deadline")
            app.button(key="load_demo").click().run()
            self.assertFalse(app.exception)
            self.assertTrue(any("模拟演示" in item.value for item in app.info))
            self.assertTrue(any("共同完成 4 道题" in item.value for item in app.caption))
