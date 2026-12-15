import unittest,tempfile
from pathlib import Path
from unittest.mock import patch
import bridge

class Test(unittest.TestCase):
    def test_boundary(self):
        with tempfile.TemporaryDirectory() as t, patch.object(bridge,'HOME',Path(t)):
            (Path(t)/'docs').mkdir()
            (Path(t)/'link').symlink_to('/tmp')
            (Path(t)/'.private').mkdir()
            self.assertEqual([r['name'] for r in bridge.files([])],['docs'])
            self.assertEqual(bridge.files(['docs']),[])
            for name in ['..','.private','link','/','docs/..','']:
                with self.assertRaises((ValueError,OSError)):
                    bridge.files([name])
    def test_unknown(self):
        with self.assertRaises(ValueError):
            bridge.dispatch(dict(action='unknown'))
