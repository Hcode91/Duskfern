# Temporary logging

Logging and checks added to track down a problem, which cost speed or fill up the log. Each is
removed or switched off once its problem is solved. Add an entry here together with any new one,
and delete the entry when it is gone.

Paths are in the core's source (branch `core-0.18`).

## Slows the game

| What | Cost | Where | Added for | Turn off when |
| --- | --- | --- | --- | --- |
| Frame checks (`FRAME n ...`) | A short hitch every 20 s, 4 times at most, plus a few MB of log. Kawaii Puzzle Quest only | `vk_frame_check.cpp`, `CheckFrame*` calls in `vk_rasterizer.cpp`, `LogShaderOnce` in `vk_recent_shaders.cpp` | Black 3D picture in Kawaii Puzzle Quest | That picture is fixed |
| Watched compute shaders (`cs=... took n ms`) | Waits for the GPU on the first 2 runs of every compute shader, and on every run of one that took 15 ms or more until it is quick again. All games | `BeginWatchedDispatch`, `EndWatchedDispatch` in `vk_rasterizer.cpp` | GPU hangs | Kawaii Puzzle Quest is playable |
| Watched effects (`effect vs=...`) | The same, for draws that build their vertices from buffers, and reads those buffers back. All games | `BeginWatchedDraw`, `EndWatchedDraw` in `vk_rasterizer.cpp` | GPU hangs | Kawaii Puzzle Quest is playable |

## Only adds to the log

| What | Limit | Where | Turn off when |
| --- | --- | --- | --- |
| Buttons the game read | 400 lines | `LogButtonChanges` in `pad.cpp` | Kawaii Puzzle Quest is playable |
| Results handed back to the CPU (`returned ...`) | 60 lines | `ReturnToCpu` in `buffer_cache.cpp`. Only the log line is temporary: the function itself is a fix | Black picture is fixed |
| Dispatches skipped as metadata clears | Once per shader | `IsComputeMetaClear` in `vk_rasterizer.cpp` | Black picture is fixed |
| Shaders that read half of EXEC | 4 shaders | `CompileModule` in `vk_pipeline_cache.cpp` | Kawaii Puzzle Quest is playable |
| Flip steps (`BACHATA_FLIP_TRACE`) | See the code | `driver.cpp`, `video_out.cpp` in `videoout` | Next clean-up |

## To look at

- Memory calls (`Kernel.Vmm`) come from shadPS4 itself. They were three quarters of a log of Kawaii
  Puzzle Quest, most of them while a level loads. Whether hiding them makes loading faster has not
  been measured.

## Stays

- The last shaders and draws kept in memory for when the GPU hangs. Written only after a hang.
- The speed, memory and processor lines (`Duskfern.Mem`, `.Cpu`, `.Gpu`), every couple of seconds.
