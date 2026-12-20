import base64
import gzip
import unittest

from check_deluxe import verify_client, verify_items


class DeluxeTests(unittest.TestCase):
    def test_viewer_identity_and_close(self):
        viewer = dict(connected=True, position=[4104.5, -60, 8.5], denied=0, windows=[[1, 5], [2, 5]],
                      pages=[["North", "FieldTest"], ["South", "FieldTest"]], current=0, closed=[0, 2], reopened=3,
                      labels=[["Gate", "FieldTest"], ["Return", "FieldTest"]],
                      messages=["extra GateDenied text", "extra RenewNorth text",
                                "extra HitNorth FieldTest text", "extra HitSouth FieldTest text"])
        verify_client(viewer, "FieldTest")
        for change in (dict(denied=1), dict(reopened=0), dict(current=2), dict(closed=[0]), dict(connected=False),
                       dict(messages=viewer["messages"] * 2), dict(pages=[["North", "RidgeTest"], ["South", "FieldTest"]])):
            with self.assertRaises(ValueError):
                verify_client(viewer | change, "FieldTest")

    def test_marker_and_refresh(self):
        def history(stale=False, strip=False):
            fields = (b"\x08\x00\x09LabViewer\x00\x09FieldTest\x03\x00\x09LabNumber\x00\x00\x01\xa1"
                      b"\x02\x00\x08LabShort\x04\xd2\x01\x00\x07LabByte\x25"
                      b"\x08\x00\x08LabFirst\x00\x05green\x08\x00\x09LabSecond\x00\x04blue\x03\x00\x08LabExtra\x00\x00\x00G")
            records = []
            for i, stage in enumerate(("OPEN", "VISIBLE", "VISIBLE", "OPEN", "VISIBLE", "OPEN")):
                material, title = ("DIAMOND", "Return") if i in (3, 4) else ("EMERALD", "Gate")
                button = fields + f"{title} FieldTest Cycle{1 if stale else i}".encode()
                if not strip or i != 2:
                    button += b"\x01\x00\x0edeluxemenus:dm\x01"
                data = base64.b64encode(gzip.compress(button)).decode()
                records.append(f"[DeluxeProbe] {stage} FieldTest {material} {data}")
            return "\n".join(records)
        verify_items(history(), "FieldTest", False)
        for bad in (history(stale=True), history(strip=True)):
            with self.assertRaises(ValueError):
                verify_items(bad, "FieldTest", False)
