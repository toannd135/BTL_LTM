"""Regression checks for dashboard metrics on platforms without Unix load averages."""
import unittest
from types import SimpleNamespace
from unittest.mock import patch

import health


class CpuHealthTest(unittest.TestCase):
    def test_missing_load_average_is_unavailable(self):
        with patch.object(health, "os", SimpleNamespace(cpu_count=lambda: 4)):
            self.assertIsNone(health._cpu_percent())

    def test_load_average_os_error_is_unavailable(self):
        def unavailable():
            raise OSError("load average unavailable")

        with patch.object(health, "os", SimpleNamespace(getloadavg=unavailable)):
            self.assertIsNone(health._cpu_percent())

    def test_available_load_is_normalized_and_capped(self):
        for load, cores, expected in [(2, 4, 50), (8, 4, 100), (0.5, None, 50)]:
            with self.subTest(load=load, cores=cores):
                metrics = SimpleNamespace(getloadavg=lambda: (load, 0, 0), cpu_count=lambda: cores)
                with patch.object(health, "os", metrics):
                    self.assertEqual(expected, health._cpu_percent())


if __name__ == "__main__":
    unittest.main()
