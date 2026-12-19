window.BENCHMARK_DATA = {
  "lastUpdate": 1797668536341,
  "repoUrl": "https://github.com/jwcarman/clew",
  "entries": {
    "Clew request path": [
      {
        "commit": {
          "author": {
            "email": "jwcarman@gmail.com",
            "name": "James Carman",
            "username": "jwcarman"
          },
          "committer": {
            "email": "jwcarman@gmail.com",
            "name": "James Carman",
            "username": "jwcarman"
          },
          "distinct": true,
          "id": "970858b5e2554d7d734c26911e24a7b6d65e6702",
          "message": "Merge branch 'polish-6b'",
          "timestamp": "2026-12-19T03:18:58-05:00",
          "tree_id": "79d8309c7e3b759fcaaf0a4eb128cecf9b0093de",
          "url": "https://github.com/jwcarman/clew/commit/970858b5e2554d7d734c26911e24a7b6d65e6702"
        },
        "date": 1797668535831,
        "tool": "jmh",
        "benches": [
          {
            "name": "org.jwcarman.clew.benchmarks.ToolCallBenchmark.toolsCallNoArguments",
            "value": 3.3507095523613173,
            "unit": "us/op",
            "extra": "iterations: 5\nforks: 3\nthreads: 1"
          },
          {
            "name": "org.jwcarman.clew.benchmarks.ToolCallBenchmark.toolsCallRecordArgument",
            "value": 7.8616299671848795,
            "unit": "us/op",
            "extra": "iterations: 5\nforks: 3\nthreads: 1"
          },
          {
            "name": "org.jwcarman.clew.benchmarks.ToolListBenchmark.toolsListFiftyTools",
            "value": 121.0952352368883,
            "unit": "us/op",
            "extra": "iterations: 5\nforks: 3\nthreads: 1"
          }
        ]
      }
    ]
  }
}