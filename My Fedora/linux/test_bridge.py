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
    def test_cli_is_not_desktop(self):
        standalone=dict(pid=401,ppid=1,exe='opencode-cli',name='opencode-cli',group='app-ptyxis.scope',token='123')
        with patch.object(bridge,'running',return_value=set()):
            self.assertFalse(bridge.menu('home',{401:standalone})[0]['active'])
    def test_activate_opencode_desktop(self):
        with patch.object(bridge,'rustdesk_service_enabled',return_value=False),patch.object(bridge,'apps') as apps,patch.object(bridge,'command') as run,patch.object(bridge,'snapshot',return_value={}),patch.object(bridge,'running',return_value=set()),patch.object(bridge.time,'sleep'):
            apps.return_value.get.return_value.get_filename.return_value='/apps/opencode.desktop'
            run.return_value.returncode=0
            bridge.manage(dict(id='OpenCode',action='start'))
            apps.return_value.get.assert_called_once_with('opencode.desktop')
            self.assertEqual(run.call_args.args[-3:],('/usr/bin/gio','launch','/apps/opencode.desktop'))
            self.assertNotIn('serve',run.call_args.args)
    def test_stop_external_desktop_only(self):
        desktop=dict(pid=401,ppid=1,exe='ai.opencode',name='ai.opencode',group='app-code.scope',token='123')
        cli=dict(desktop,pid=404,exe='opencode-cli')
        with patch.object(bridge,'snapshot',side_effect=[{401:desktop,404:cli},{404:cli}]),patch.object(bridge,'running',return_value=set()),patch.object(bridge,'request_quit',return_value=False),patch.object(bridge,'terminate') as stop,patch.object(bridge.time,'sleep'):
            r=bridge.manage(dict(id='OpenCode',action='stop',own=False,refs=['401@123']))
            stop.assert_called_once_with('401@123')
            self.assertFalse(r['active'])
    def test_io(self):
        with patch.object(bridge,'HOME',Path('.')): r=bridge.io_rates((2,100,300,{'sda':(1000,200,250)}),(3,2100,320,{'sda':(1000,800,500)}))
        self.assertEqual((r['rx'],r['tx'],r['write'],r['disk']),(2000,20,600,25))
