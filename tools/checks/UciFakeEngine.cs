using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Threading;

// 可重复的 UCI 对端，用来测试 UciEngine.searchSmart 的停止、多主变污染和超时。
// 编译：csc.exe /nologo /out:UciFakeEngine.exe UciFakeEngine.cs
class UciFakeEngine {
    static int multiPv = 1;
    static string scenario = "NORMAL";
    static Thread worker;
    static readonly object gate = new object();
    static readonly AutoResetEvent stopSignal = new AutoResetEvent(false);
    static readonly ManualResetEvent finished = new ManualResetEvent(true);

    static void Out(string s) { Console.WriteLine(s); Console.Out.Flush(); }

    static string Field(string line, string name) {
        var p = line.Split(new[] { ' ' }, StringSplitOptions.RemoveEmptyEntries);
        for (int i = 0; i + 1 < p.Length; i++) if (p[i] == name) return p[i + 1];
        return "";
    }

    static string UciMove(string depth, int rank) {
        if (scenario == "MATE") return "d0d1";
        if (rank == 1) return "a0a1";
        return "b0b1";
    }

    static void Emit(string depth, int rank, string score, string pv) {
        string rankText = multiPv > 1 ? " multipv " + rank : "";
        Out("info depth " + depth + " seldepth " + depth + rankText + " score " + score + " pv " + pv);
    }

    static void RunInfinite(string tag) {
        stopSignal.Reset();
        finished.Reset();
        worker = new Thread(delegate() {
            try {
                bool sawStop = false;
                for (int d = 1; d <= 40; d++) {
                    if (scenario == "SILENT") {
                        Emit("1", 1, "cp 20", "a0a1 c0c1");
                        break;
                    }
                    if (scenario == "SHALLOWMATE") {
                        // 置换表取回式的浅层杀棋：d1 就报 mate 15（证明它至少要 d29），然后沉默。
                        Emit("1", 1, "mate 15", "a0a1 c0c1");
                        break;
                    }
                    if (scenario == "MATE" && d >= 3) {
                        // mate 3 至少要 d5 才证明；d3/d4 未证明，d5 确认第 1 层，d6 确认第 2 层才该停。
                        Emit(d.ToString(), 1, "mate 3", "d0d1 e0f0");
                        if (d >= 6) break;
                        continue;
                    }
                    // 与真实 MultiPV 一样，同一层先第一主变、后第二主变；若引擎仍处于
                    // MultiPV=2，旧解析会把后写的第二名覆盖到 buckets[depth]。
                    int ranks = multiPv > 1 ? multiPv : 1;
                    for (int rank = 1; rank <= ranks; rank++) {
                        Emit(d.ToString(), rank, "cp 20", UciMove(d.ToString(), rank) + " c0c1 d0d2");
                    }
                    if (stopSignal.WaitOne(18)) { sawStop = true; break; }
                }
                if (!sawStop) stopSignal.WaitOne(scenario == "SILENT" ? 5000 : 1000);
                string finalMove = scenario == "SWITCH" ? "b0b1" : UciMove("final", 1);
                Out("bestmove " + finalMove + " ponder c0c1");
            } finally {
                finished.Set();
            }
        });
        worker.IsBackground = true;
        worker.Start();
        GC.KeepAlive(tag);
    }

    static void Main() {
        string line;
        while ((line = Console.ReadLine()) != null) {
            line = line.Trim();
            if (line == "uci") {
                Out("id name UciFakeEngine"); Out("id author xq2 check"); Out("uciok");
            } else if (line.StartsWith("setoption ")) {
                if (line.StartsWith("setoption name MultiPV value ")) {
                    int v;
                    if (int.TryParse(line.Substring("setoption name MultiPV value ".Length), out v)) multiPv = Math.Max(1, v);
                }
            } else if (line == "isready") {
                Out("readyok");
            } else if (line.StartsWith("position fen ")) {
                var p = line.Substring("position fen ".Length).Split(' ');
                scenario = p.Length > 0 ? p[0] : "NORMAL";
            } else if (line.StartsWith("go infinite")) {
                RunInfinite(scenario);
            } else if (line.StartsWith("go depth ")) {
                // 供 search(MultiPV=2) 预置实例状态，同步回一条完整结果。
                for (int rank = 1; rank <= multiPv; rank++) Emit("1", rank, "cp 20", UciMove("1", rank) + " c0c1");
                Out("bestmove a0a1 ponder c0c1");
            } else if (line == "stop") {
                stopSignal.Set();
            } else if (line == "quit") {
                stopSignal.Set();
                break;
            }
        }
    }
}
