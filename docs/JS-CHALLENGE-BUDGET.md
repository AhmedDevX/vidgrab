# A hard budget on the JavaScript challenge: what it would take

Not built. This is the plan and the exact hooks, so the answer to "can it be capped" is concrete.

## Why it is not a flag

The challenge is solved inside yt-dlp's extraction, in the bundled Python runtime, by quickjs. yt-dlp
has no option that bounds it: `--socket-timeout`, `--retries` and `--extractor-retries` all sit around
the network, not around the challenge. In his 1.6.43 log `tv` spent 55 s and `mweb` 78 s inside it
before the client was abandoned, with no byte written.

## What the app already has

`YoutubeDL.getInstance().destroyProcessById(procId)` is the kill, and it is already used in three
places: the cancel path (`DownloadService.kt:157`), the paused-subs process (`:158`), the audio step
(`:160`), and `WatchPage.kt:55` already kills a process after a sleep. The job owns its process id
(`DownloadService.kt:129`, `val procId get() = "vidgrab-$id"`).

## The shape of the change

1. A watchdog started next to `execute` (`DownloadService.kt:887`): a thread that waits
   `CHALLENGE_BUDGET_MS` (30 s is the number his log supports: it is past the point where a
   challenge-free client has answered and short of the 55 s and 78 s the two expensive ones spent) and,
   if no media byte has arrived in that window, calls `destroyProcessById(job.procId)` and sets
   `job.budgetKilled = true`.
2. The progress callback clears the deadline: any line from yt-dlp that reports a byte or a destination
   means the challenge is behind us and the budget no longer applies to this attempt.
3. The catch block reads the flag before it reads `job.cancelled()`: a killed attempt is a **failed
   client**, not a cancel, so it moves down the ladder (`continue`) instead of throwing the job away.
   The distinction matters: `destroyProcessById` makes `execute` return normally, and today a normal
   return that is not a cancel is treated as success.
4. The timing line records it: `DlTiming.mark(job, "challenge budget spent on client=<x>")`, so the next
   log says whether 30 s is the right number.

## Size and risk

One file, about 40 lines, plus the flag on the job. The risk is the ordering in (3): getting it wrong
either turns a cancel into a retry loop or turns a budget kill into a silent failure. That is why it
wants its own build and its own log, not a rider on another fix.

## What it does not fix

If the only client that works for a link is one that solves a challenge, a cap does not make that link
download; it makes the failure arrive in 30 s instead of 78. The ordering change in 1.6.43 (challenge
clients last) is what avoids the cost in the common case; this cap is the backstop.
