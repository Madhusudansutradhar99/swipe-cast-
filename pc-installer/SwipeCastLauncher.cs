using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.IO;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using System.Web.Script.Serialization;
using System.Windows.Forms;

namespace SwipeCastProLauncher
{
    internal static class NativeWin
    {
        [StructLayout(LayoutKind.Sequential)]
        public struct MOUSEINPUT { public int dx, dy; public uint mouseData, dwFlags, time; public IntPtr dwExtraInfo; }
        [StructLayout(LayoutKind.Sequential)]
        public struct KEYBDINPUT { public ushort wVk, wScan; public uint dwFlags, time; public IntPtr dwExtraInfo; }
        [StructLayout(LayoutKind.Explicit)]
        public struct INPUTUNION { [FieldOffset(0)] public MOUSEINPUT mi; [FieldOffset(0)] public KEYBDINPUT ki; }
        [StructLayout(LayoutKind.Sequential)]
        public struct INPUT { public uint type; public INPUTUNION U; }

        [DllImport("user32.dll")] public static extern uint SendInput(uint n, INPUT[] p, int cb);
        [DllImport("user32.dll")] public static extern void mouse_event(uint f, int dx, int dy, int d, IntPtr e);
        [DllImport("user32.dll")] public static extern void keybd_event(byte vk, byte s, uint f, IntPtr e);
        [DllImport("user32.dll")] public static extern bool LockWorkStation();
        [DllImport("user32.dll")] public static extern IntPtr SendMessageW(IntPtr h, uint m, IntPtr w, IntPtr l);
        [DllImport("kernel32.dll")] public static extern uint SetThreadExecutionState(uint es);
        [DllImport("powrprof.dll")] public static extern bool SetSuspendState(bool hib, bool force, bool dis);

        public static void Vk(byte k)
        {
            keybd_event(k, 0, 0, IntPtr.Zero);
            keybd_event(k, 0, 2, IntPtr.Zero);
        }

        public static void Combo(params byte[] ks)
        {
            for (int i = 0; i < ks.Length; i++) keybd_event(ks[i], 0, 0, IntPtr.Zero);
            for (int i = ks.Length - 1; i >= 0; i--) keybd_event(ks[i], 0, 2, IntPtr.Zero);
        }

        public static void TypeText(string txt)
        {
            if (string.IsNullOrEmpty(txt)) return;
            List<INPUT> list = new List<INPUT>();
            for (int i = 0; i < txt.Length; i++)
            {
                char ch = txt[i];
                if (ch == '\n') { Vk(0x0D); continue; }
                if (ch == '\t') { Vk(0x09); continue; }
                if (ch == '\r') continue;
                INPUT d = new INPUT(); d.type = 1; d.U.ki = new KEYBDINPUT { wScan = (ushort)ch, dwFlags = 4 };
                INPUT u = new INPUT(); u.type = 1; u.U.ki = new KEYBDINPUT { wScan = (ushort)ch, dwFlags = 6 };
                list.Add(d);
                list.Add(u);
            }
            if (list.Count > 0)
            {
                SendInput((uint)list.Count, list.ToArray(), Marshal.SizeOf(typeof(INPUT)));
            }
        }
    }

    internal static class PythonFinder
    {
        public static string FindPythonExe(bool windowed)
        {
            string exeName = windowed ? "pythonw.exe" : "python.exe";
            string userProf = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
            string localApp = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
            string[] candidates = new string[]
            {
                Path.Combine(userProf, "anaconda3", exeName),
                Path.Combine(userProf, "miniconda3", exeName),
                Path.Combine(localApp, "Programs", "Python", "Python313", exeName),
                Path.Combine(localApp, "Programs", "Python", "Python312", exeName),
                Path.Combine(localApp, "Programs", "Python", "Python311", exeName),
                Path.Combine(localApp, "Programs", "Python", "Python310", exeName)
            };
            for (int i = 0; i < candidates.Length; i++)
            {
                if (File.Exists(candidates[i])) return candidates[i];
            }
            string pathEnv = Environment.GetEnvironmentVariable("PATH") ?? "";
            string[] dirs = pathEnv.Split(';');
            for (int i = 0; i < dirs.Length; i++)
            {
                string d = dirs[i].Trim();
                if (string.IsNullOrEmpty(d)) continue;
                try
                {
                    string p = Path.Combine(d, exeName);
                    if (File.Exists(p)) return p;
                }
                catch { }
            }
            return null;
        }

        public static bool CanRunFullDesktopApp(string baseDir, out string pythonwExe)
        {
            pythonwExe = FindPythonExe(true);
            string pythonConsole = FindPythonExe(false);
            if (string.IsNullOrEmpty(pythonConsole) || !File.Exists(Path.Combine(baseDir, "desktop_app.py")))
            {
                return false;
            }
            if (string.IsNullOrEmpty(pythonwExe)) pythonwExe = pythonConsole;

            // Fast O(1) check in standard site-packages avoids 4-5s double PySide6 import delay
            try
            {
                string pyDir = Path.GetDirectoryName(pythonConsole);
                if (!string.IsNullOrEmpty(pyDir))
                {
                    string sp = Path.Combine(pyDir, "Lib", "site-packages");
                    if (Directory.Exists(Path.Combine(sp, "PySide6"))
                        && Directory.Exists(Path.Combine(sp, "aiohttp"))
                        && Directory.Exists(Path.Combine(sp, "qrcode"))
                        && Directory.Exists(Path.Combine(sp, "PIL")))
                    {
                        return true;
                    }
                }
            }
            catch { }

            try
            {
                ProcessStartInfo psi = new ProcessStartInfo(pythonConsole, "-c \"import PySide6, aiohttp, qrcode, PIL\"")
                {
                    UseShellExecute = false,
                    CreateNoWindow = true,
                    WindowStyle = ProcessWindowStyle.Hidden
                };
                using (Process p = Process.Start(psi))
                {
                    if (p != null && p.WaitForExit(15000))
                    {
                        return p.ExitCode == 0;
                    }
                }
            }
            catch { }
            return false;
        }
    }

    public class FallbackReceiverForm : Form
    {
        private readonly string _baseDir;
        private readonly string _saveDir;
        private Label _statusPill;
        private Label _infoLbl;
        private PictureBox _previewBox;
        private ListBox _logList;
        private string _lastSavedPath = "";
        private volatile bool _alive = true;

        public FallbackReceiverForm(string baseDir)
        {
            _baseDir = baseDir;
            _saveDir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.MyPictures), "SwipeCast");
            Directory.CreateDirectory(_saveDir);

            Text = "SwipeCast Pro — Auto Receiver";
            Size = new Size(760, 520);
            MinimumSize = new Size(640, 440);
            StartPosition = FormStartPosition.CenterScreen;
            BackColor = Color.FromArgb(14, 15, 20);
            ForeColor = Color.FromArgb(245, 246, 250);
            Font = new Font("Segoe UI", 9.5f);
            try
            {
                string ico = Path.Combine(baseDir, "assets", "swipecast.ico");
                if (File.Exists(ico)) Icon = new Icon(ico);
            }
            catch { }

            Panel header = new Panel { Dock = DockStyle.Top, Height = 64, BackColor = Color.FromArgb(22, 24, 33), Padding = new Padding(18, 12, 18, 12) };
            Label title = new Label
            {
                Text = "SwipeCast Pro",
                Font = new Font("Segoe UI", 15f, FontStyle.Bold),
                ForeColor = Color.FromArgb(250, 250, 252),
                AutoSize = true,
                Location = new Point(18, 10)
            };
            Label sub = new Label
            {
                Text = "Auto-Connect Native Mode (Zero Extra Setup)",
                Font = new Font("Segoe UI", 8.5f),
                ForeColor = Color.FromArgb(156, 163, 175),
                AutoSize = true,
                Location = new Point(20, 38)
            };
            _statusPill = new Label
            {
                Text = "● Scanning Phone...",
                Font = new Font("Segoe UI", 9.5f, FontStyle.Bold),
                ForeColor = Color.FromArgb(251, 191, 36),
                BackColor = Color.FromArgb(42, 34, 22),
                AutoSize = true,
                Padding = new Padding(10, 5, 10, 5),
                Anchor = AnchorStyles.Top | AnchorStyles.Right,
                Location = new Point(530, 18)
            };
            header.Controls.Add(title);
            header.Controls.Add(sub);
            header.Controls.Add(_statusPill);

            Panel body = new Panel { Dock = DockStyle.Fill, Padding = new Padding(16) };
            _previewBox = new PictureBox
            {
                Dock = DockStyle.Fill,
                SizeMode = PictureBoxSizeMode.Zoom,
                BackColor = Color.FromArgb(24, 26, 36)
            };

            Panel rightCol = new Panel { Dock = DockStyle.Right, Width = 250, Padding = new Padding(12, 0, 0, 0) };
            _infoLbl = new Label
            {
                Text = "Open SwipeCast Pro on your phone (same Wi-Fi or Hotspot). Connects automatically!",
                Dock = DockStyle.Top,
                Height = 58,
                ForeColor = Color.FromArgb(203, 213, 225)
            };
            _logList = new ListBox
            {
                Dock = DockStyle.Fill,
                BackColor = Color.FromArgb(20, 22, 31),
                ForeColor = Color.FromArgb(226, 232, 240),
                BorderStyle = BorderStyle.FixedSingle
            };
            Button btnOpenLast = new Button
            {
                Text = "Open Last File",
                Dock = DockStyle.Bottom,
                Height = 36,
                FlatStyle = FlatStyle.Flat,
                BackColor = Color.FromArgb(37, 99, 235),
                ForeColor = Color.White
            };
            btnOpenLast.FlatAppearance.BorderSize = 0;
            btnOpenLast.Click += delegate
            {
                if (!string.IsNullOrEmpty(_lastSavedPath) && File.Exists(_lastSavedPath))
                {
                    Process.Start(new ProcessStartInfo(_lastSavedPath) { UseShellExecute = true });
                }
            };
            Button btnFolder = new Button
            {
                Text = "Open SwipeCast Folder",
                Dock = DockStyle.Bottom,
                Height = 34,
                FlatStyle = FlatStyle.Flat,
                BackColor = Color.FromArgb(34, 38, 52),
                ForeColor = Color.White
            };
            btnFolder.FlatAppearance.BorderSize = 0;
            btnFolder.Click += delegate { Process.Start("explorer.exe", _saveDir); };

            rightCol.Controls.Add(_logList);
            rightCol.Controls.Add(_infoLbl);
            rightCol.Controls.Add(btnFolder);
            rightCol.Controls.Add(btnOpenLast);

            body.Controls.Add(_previewBox);
            body.Controls.Add(rightCol);

            Controls.Add(body);
            Controls.Add(header);

            FormClosing += delegate { _alive = false; };
            Thread t = new Thread(AutoConnectWorker) { IsBackground = true };
            t.SetApartmentState(ApartmentState.STA);
            t.Start();
        }

        private void Log(string msg)
        {
            if (!_alive || IsDisposed) return;
            try
            {
                BeginInvoke((MethodInvoker)delegate
                {
                    _logList.Items.Insert(0, DateTime.Now.ToString("HH:mm:ss ") + msg);
                    while (_logList.Items.Count > 50) _logList.Items.RemoveAt(_logList.Items.Count - 1);
                });
            }
            catch { }
        }

        private void SetStatus(string text, bool connected)
        {
            if (!_alive || IsDisposed) return;
            try
            {
                BeginInvoke((MethodInvoker)delegate
                {
                    _statusPill.Text = text;
                    if (connected)
                    {
                        _statusPill.ForeColor = Color.FromArgb(110, 231, 183);
                        _statusPill.BackColor = Color.FromArgb(16, 52, 42);
                    }
                    else
                    {
                        _statusPill.ForeColor = Color.FromArgb(251, 191, 36);
                        _statusPill.BackColor = Color.FromArgb(42, 34, 22);
                    }
                });
            }
            catch { }
        }

        private List<string> FindCandidatePhoneIps()
        {
            List<string> candidates = new List<string>();
            List<string> prefixes = new List<string>();
            try
            {
                NetworkInterface[] nics = NetworkInterface.GetAllNetworkInterfaces();
                for (int i = 0; i < nics.Length; i++)
                {
                    NetworkInterface ni = nics[i];
                    if (ni.OperationalStatus != OperationalStatus.Up) continue;
                    if (ni.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;
                    IPInterfaceProperties props = ni.GetIPProperties();
                    for (int g = 0; g < props.GatewayAddresses.Count; g++)
                    {
                        IPAddress addr = props.GatewayAddresses[g].Address;
                        if (addr.AddressFamily == AddressFamily.InterNetwork)
                        {
                            string s = addr.ToString();
                            if (!candidates.Contains(s)) candidates.Add(s);
                        }
                    }
                    for (int u = 0; u < props.UnicastAddresses.Count; u++)
                    {
                        IPAddress addr = props.UnicastAddresses[u].Address;
                        if (addr.AddressFamily == AddressFamily.InterNetwork)
                        {
                            string s = addr.ToString();
                            int dot = s.LastIndexOf('.');
                            if (dot > 0)
                            {
                                string pref = s.Substring(0, dot + 1);
                                if (!prefixes.Contains(pref)) prefixes.Add(pref);
                            }
                        }
                    }
                }
            }
            catch { }
            if (!candidates.Contains("192.168.43.1")) candidates.Add("192.168.43.1");
            if (!candidates.Contains("172.20.10.1")) candidates.Add("172.20.10.1");
            for (int p = 0; p < prefixes.Count; p++)
            {
                string gw = prefixes[p] + "1";
                if (!candidates.Contains(gw)) candidates.Add(gw);
            }
            // Also fast parallel probe across active /24 subnet for shared router Wi-Fi
            for (int p = 0; p < prefixes.Count; p++)
            {
                string pref = prefixes[p];
                List<TcpClient> probes = new List<TcpClient>();
                List<IAsyncResult> ars = new List<IAsyncResult>();
                List<string> ips = new List<string>();
                for (int h = 1; h <= 254; h++)
                {
                    string ip = pref + h.ToString();
                    if (candidates.Contains(ip)) continue;
                    try
                    {
                        TcpClient c = new TcpClient();
                        IAsyncResult ar = c.BeginConnect(ip, 8787, null, null);
                        probes.Add(c);
                        ars.Add(ar);
                        ips.Add(ip);
                    }
                    catch { }
                }
                Thread.Sleep(240);
                for (int j = 0; j < probes.Count; j++)
                {
                    try
                    {
                        if (ars[j].IsCompleted && probes[j].Connected)
                        {
                            candidates.Add(ips[j]);
                        }
                    }
                    catch { }
                    try { probes[j].Close(); } catch { }
                }
            }
            return candidates;
        }

        private bool IsPhoneReady(string ip)
        {
            try
            {
                using (TcpClient probe = new TcpClient())
                {
                    IAsyncResult ar = probe.BeginConnect(ip, 8788, null, null);
                    if (!ar.AsyncWaitHandle.WaitOne(280, false)) return false;
                    probe.EndConnect(ar);
                    return true;
                }
            }
            catch { return false; }
        }

        private void AutoConnectWorker()
        {
            JavaScriptSerializer js = new JavaScriptSerializer { MaxJsonLength = 32 * 1024 * 1024 };
            while (_alive)
            {
                try
                {
                    SetStatus("● Scanning Phone...", false);
                    List<string> cands = FindCandidatePhoneIps();
                    string hitIp = null;
                    for (int i = 0; i < cands.Count; i++)
                    {
                        if (!_alive) return;
                        if (IsPhoneReady(cands[i]))
                        {
                            hitIp = cands[i];
                            break;
                        }
                    }
                    if (hitIp == null)
                    {
                        Thread.Sleep(1500);
                        continue;
                    }

                    using (TcpClient tcp = new TcpClient())
                    {
                        tcp.NoDelay = true;
                        tcp.Connect(hitIp, 8788);
                        NetworkStream ns = tcp.GetStream();
                        UTF8Encoding utf8 = new UTF8Encoding(false);
                        StreamReader rd = new StreamReader(ns, utf8);
                        StreamWriter wr = new StreamWriter(ns, utf8) { AutoFlush = true };

                        wr.WriteLine("{\"type\":\"hello\",\"host\":" + js.Serialize(Environment.MachineName) + "}");
                        SetStatus("● Connected: " + hitIp, true);
                        Log("Auto-linked to Phone at " + hitIp);

                        bool pcScreenOn = false;
                        bool pcScreenHd = false;
                        DateTime nextFrame = DateTime.UtcNow;

                        while (_alive && tcp.Connected)
                        {
                            bool worked = false;
                            while (ns.DataAvailable)
                            {
                                string line = rd.ReadLine();
                                if (line == null) break;
                                worked = true;
                                if (line.Length == 0) continue;
                                try
                                {
                                    Dictionary<string, object> m = js.Deserialize<Dictionary<string, object>>(line);
                                    HandlePhoneMessage(m, wr, js, ref pcScreenOn, ref pcScreenHd);
                                }
                                catch { }
                            }
                            if (tcp.Client.Poll(0, SelectMode.SelectRead) && tcp.Client.Available == 0 && !ns.DataAvailable)
                            {
                                break;
                            }
                            if (pcScreenOn && DateTime.UtcNow >= nextFrame)
                            {
                                nextFrame = DateTime.UtcNow.AddMilliseconds(50);
                                SendPcScreenFrame(wr, js, pcScreenHd);
                            }
                            else if (!worked)
                            {
                                Thread.Sleep(12);
                            }
                        }
                    }
                    Log("Phone disconnected, re-scanning...");
                }
                catch { }
                Thread.Sleep(1200);
            }
        }

        private static string GetStr(Dictionary<string, object> m, string k)
        {
            object v;
            return (m != null && m.TryGetValue(k, out v) && v != null) ? v.ToString() : "";
        }

        private static int GetInt(Dictionary<string, object> m, string k, int defVal)
        {
            object v;
            if (m == null || !m.TryGetValue(k, out v) || v == null) return defVal;
            int res;
            if (int.TryParse(v.ToString(), out res)) return res;
            double d;
            if (double.TryParse(v.ToString(), out d)) return (int)Math.Round(d);
            return defVal;
        }

        private static double GetDbl(Dictionary<string, object> m, string k, double defVal)
        {
            object v;
            double d;
            if (m != null && m.TryGetValue(k, out v) && v != null && double.TryParse(v.ToString(), out d)) return d;
            return defVal;
        }

        private void HandlePhoneMessage(Dictionary<string, object> m, StreamWriter wr, JavaScriptSerializer js, ref bool pcScreenOn, ref bool pcScreenHd)
        {
            string kind = GetStr(m, "kind");
            if (kind == "ping")
            {
                object tVal = m.ContainsKey("t") ? m["t"] : 0;
                wr.WriteLine("{\"type\":\"pong\",\"t\":" + js.Serialize(tVal) + "}");
            }
            else if (kind == "pc_screen")
            {
                object en;
                pcScreenOn = m.TryGetValue("enabled", out en) && Convert.ToBoolean(en);
                object hd;
                pcScreenHd = m.TryGetValue("hd", out hd) && Convert.ToBoolean(hd);
            }
            else if (kind == "download_file")
            {
                string url = GetStr(m, "url");
                string fn = Path.GetFileName(GetStr(m, "filename"));
                if (string.IsNullOrEmpty(fn)) fn = "file.bin";
                string dst = Path.Combine(_saveDir, DateTime.Now.ToString("HHmmss_") + fn);
                using (WebClient wc = new WebClient())
                {
                    wc.DownloadFile(url, dst);
                }
                _lastSavedPath = dst;
                Log("Received: " + Path.GetFileName(dst));
                string ext = Path.GetExtension(dst).ToLowerInvariant();
                if (ext == ".png" || ext == ".jpg" || ext == ".jpeg" || ext == ".bmp" || ext == ".gif")
                {
                    try
                    {
                        byte[] raw = File.ReadAllBytes(dst);
                        using (MemoryStream ms = new MemoryStream(raw))
                        {
                            Image im = Image.FromStream(ms);
                            Bitmap copy = new Bitmap(im);
                            BeginInvoke((MethodInvoker)delegate
                            {
                                Image old = _previewBox.Image;
                                _previewBox.Image = copy;
                                if (old != null) old.Dispose();
                            });
                        }
                    }
                    catch { }
                }
                wr.WriteLine("{\"type\":\"ack\",\"kind\":\"file\"}");
            }
            else if (kind == "text")
            {
                string txt = GetStr(m, "text");
                BeginInvoke((MethodInvoker)delegate
                {
                    try { Clipboard.SetText(txt); } catch { }
                });
                Log("Clipboard: " + (txt.Length > 36 ? txt.Substring(0, 36) + "..." : txt));
                wr.WriteLine("{\"type\":\"ack\",\"kind\":\"text\"}");
            }
            else if (kind == "mouse")
            {
                string action = GetStr(m, "action");
                if (action == "move") NativeWin.mouse_event(1, GetInt(m, "dx", 0), GetInt(m, "dy", 0), 0, IntPtr.Zero);
                else if (action == "abs_move" || action == "abs_click" || action == "abs_right_click")
                {
                    Rectangle vs = SystemInformation.VirtualScreen;
                    int ax = (int)(vs.Left + GetDbl(m, "nx", 0.5) * vs.Width);
                    int ay = (int)(vs.Top + GetDbl(m, "ny", 0.5) * vs.Height);
                    Cursor.Position = new Point(ax, ay);
                    if (action == "abs_click") NativeWin.mouse_event(6, 0, 0, 0, IntPtr.Zero);
                    else if (action == "abs_right_click") NativeWin.mouse_event(24, 0, 0, 0, IntPtr.Zero);
                }
                else if (action == "left_click") NativeWin.mouse_event(6, 0, 0, 0, IntPtr.Zero);
                else if (action == "left_down") NativeWin.mouse_event(2, 0, 0, 0, IntPtr.Zero);
                else if (action == "left_up") NativeWin.mouse_event(4, 0, 0, 0, IntPtr.Zero);
                else if (action == "right_click") NativeWin.mouse_event(24, 0, 0, 0, IntPtr.Zero);
                else if (action == "middle_click") NativeWin.mouse_event(96, 0, 0, 0, IntPtr.Zero);
                else if (action == "double_click") { NativeWin.mouse_event(6, 0, 0, 0, IntPtr.Zero); NativeWin.mouse_event(6, 0, 0, 0, IntPtr.Zero); }
                else if (action == "scroll")
                {
                    int dv = GetInt(m, "delta", 0); if (dv != 0) NativeWin.mouse_event(0x0800, 0, 0, dv, IntPtr.Zero);
                    int hd = GetInt(m, "hdelta", 0); if (hd != 0) NativeWin.mouse_event(0x1000, 0, 0, hd, IntPtr.Zero);
                }
                else if (action == "zoom")
                {
                    NativeWin.keybd_event(0x11, 0, 0, IntPtr.Zero);
                    NativeWin.mouse_event(0x0800, 0, 0, GetInt(m, "delta", 0), IntPtr.Zero);
                    NativeWin.keybd_event(0x11, 0, 2, IntPtr.Zero);
                }
                else if (action == "back") NativeWin.Combo(0x12, 0x25);
                else if (action == "forward") NativeWin.Combo(0x12, 0x27);
                else if (action == "task_view") NativeWin.Combo(0x5B, 0x09);
                else if (action == "show_desktop") NativeWin.Combo(0x5B, 0x44);
                else if (action == "desktop_prev") NativeWin.Combo(0x11, 0x5B, 0x25);
                else if (action == "desktop_next") NativeWin.Combo(0x11, 0x5B, 0x27);
            }
            else if (kind == "keyboard")
            {
                string txt = GetStr(m, "text");
                if (!string.IsNullOrEmpty(txt)) NativeWin.TypeText(txt);
                string combo = GetStr(m, "combo");
                if (combo == "ctrl_c") NativeWin.Combo(0x11, 0x43);
                else if (combo == "ctrl_v") NativeWin.Combo(0x11, 0x56);
                else if (combo == "ctrl_x") NativeWin.Combo(0x11, 0x58);
                else if (combo == "ctrl_z") NativeWin.Combo(0x11, 0x5A);
                else if (combo == "ctrl_a") NativeWin.Combo(0x11, 0x41);
                else if (combo == "alt_tab") NativeWin.Combo(0x12, 0x09);
                string key = GetStr(m, "key");
                if (key == "enter") NativeWin.Vk(0x0D);
                else if (key == "backspace") NativeWin.Vk(0x08);
                else if (key == "delete") NativeWin.Vk(0x2E);
                else if (key == "escape" || key == "esc") NativeWin.Vk(0x1B);
                else if (key == "tab") NativeWin.Vk(0x09);
                else if (key == "space") NativeWin.Vk(0x20);
                else if (key == "up") NativeWin.Vk(0x26);
                else if (key == "down") NativeWin.Vk(0x28);
                else if (key == "left") NativeWin.Vk(0x25);
                else if (key == "right") NativeWin.Vk(0x27);
                else if (key == "win") NativeWin.Vk(0x5B);
            }
            else if (kind == "pc_control")
            {
                string cmd = GetStr(m, "command");
                if (cmd == "wake") { NativeWin.SetThreadExecutionState(3); NativeWin.mouse_event(1, 2, 0, 0, IntPtr.Zero); NativeWin.mouse_event(1, -2, 0, 0, IntPtr.Zero); }
                else if (cmd == "screen_off") NativeWin.SendMessageW((IntPtr)0xFFFF, 0x0112, (IntPtr)0xF170, (IntPtr)2);
                else if (cmd == "lock") NativeWin.LockWorkStation();
                else if (cmd == "sleep") { NativeWin.SetThreadExecutionState(0x80000000); NativeWin.SetSuspendState(false, false, false); }
                else if (cmd == "shutdown") Process.Start("shutdown", "/s /t 5");
                else if (cmd == "restart") Process.Start("shutdown", "/r /t 5");
                else if (cmd == "cancel_shutdown") Process.Start("shutdown", "/a");
                else if (cmd == "vol_up") NativeWin.Vk(0xAF);
                else if (cmd == "vol_down") NativeWin.Vk(0xAE);
                else if (cmd == "vol_mute") NativeWin.Vk(0xAD);
                else if (cmd == "media_play_pause") NativeWin.Vk(0xB3);
            }
        }

        private static void SendPcScreenFrame(StreamWriter wr, JavaScriptSerializer js, bool hd)
        {
            try
            {
                Rectangle vs = SystemInformation.VirtualScreen;
                using (Bitmap bmp = new Bitmap(vs.Width, vs.Height))
                using (Graphics g = Graphics.FromImage(bmp))
                {
                    g.CopyFromScreen(vs.Left, vs.Top, 0, 0, bmp.Size);
                    Point cp = Cursor.Position;
                    int cx = cp.X - vs.Left;
                    int cy = cp.Y - vs.Top;
                    Point[] pts = new Point[] { new Point(cx, cy), new Point(cx, cy + 20), new Point(cx + 5, cy + 15), new Point(cx + 13, cy + 14) };
                    g.FillPolygon(Brushes.White, pts);
                    g.DrawPolygon(Pens.Black, pts);
                    int maxW = hd ? 1280 : 960;
                    Bitmap outBmp = bmp;
                    if (bmp.Width > maxW)
                    {
                        int nw = maxW;
                        int nh = (int)(bmp.Height * ((double)maxW / bmp.Width));
                        outBmp = new Bitmap(nw, nh);
                        using (Graphics sg = Graphics.FromImage(outBmp))
                        {
                            sg.InterpolationMode = InterpolationMode.Bilinear;
                            sg.DrawImage(bmp, 0, 0, nw, nh);
                        }
                    }
                    try
                    {
                        using (MemoryStream ms = new MemoryStream())
                        {
                            outBmp.Save(ms, ImageFormat.Jpeg);
                            string b64 = Convert.ToBase64String(ms.ToArray());
                            wr.WriteLine("{\"type\":\"pc_frame\",\"data\":" + js.Serialize(b64) + "}");
                        }
                    }
                    finally
                    {
                        if (!object.ReferenceEquals(outBmp, bmp)) outBmp.Dispose();
                    }
                }
            }
            catch { }
        }
    }

    internal static class Program
    {
        [STAThread]
        private static void Main()
        {
            string baseDir = AppDomain.CurrentDomain.BaseDirectory;
            string pythonw;
            if (PythonFinder.CanRunFullDesktopApp(baseDir, out pythonw))
            {
                try
                {
                    ProcessStartInfo psi = new ProcessStartInfo(pythonw, "\"" + Path.Combine(baseDir, "desktop_app.py") + "\"")
                    {
                        WorkingDirectory = baseDir,
                        UseShellExecute = false
                    };
                    Process.Start(psi);
                    return;
                }
                catch { }
            }

            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            Application.Run(new FallbackReceiverForm(baseDir));
        }
    }
}
