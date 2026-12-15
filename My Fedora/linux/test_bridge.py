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
    def test_storage(self):
        with tempfile.TemporaryDirectory() as t, patch.object(bridge,'HOME',Path(t)):
            base=Path(t)/'My Fedora'
            base.mkdir()
            out=bridge.store(dict(bucket='Chats',messages=['test']))
            self.assertTrue((base/out['saved']).is_file())
            with self.assertRaises(ValueError):
                bridge.store(dict(bucket='../outside'))
            (base/'Photos').symlink_to('/tmp')
            with self.assertRaises(OSError):
                bridge.store(dict(bucket='Photos',image='/9j/2Q=='))
    def test_detect_desktop(self):
        desktop=dict(pid=901,ppid=1,exe='ai.opencode',name='ai.opencode',group='app-code.scope',token='123')
        helper=dict(desktop,pid=902,ppid=901,exe='opencode-cli')
        with patch.object(bridge,'running',return_value=set()):
            item=bridge.menu('home',{901:desktop,902:helper})[0]
            self.assertTrue(item['active'])
            self.assertEqual(item['refs'],['901@123'])
        self.assertFalse(bridge.eligible(dict(desktop,exe='gnome-shell')))
    def test_changed_pid(self):
        with patch.object(bridge.os,'pidfd_open',return_value=300),patch.object(bridge.os,'close'),patch.object(bridge,'snapshot',return_value={301:dict(pid=301,token='new')}),patch.object(bridge.signal,'pidfd_send_signal') as send:
            with self.assertRaises(RuntimeError):
                bridge.terminate('301@old')
            send.assert_not_called()
