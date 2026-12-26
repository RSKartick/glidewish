# Vivo Notes · Gemini 4 Live device run

The phone started with the focused test phrase from the earlier run. Each request supplied an arithmetic question, an observation ID and a focused field descriptor. The expected answer and existing note contents stayed local. The executor inserted a space before each approved answer. Every device readback matched the entire expected sequence through that step.

| Call | Question | Gemini TYPE | Readback |
| ---: | --- | ---: | --- |
| 1 | 9 − 8 | 1 | Match |
| 2 | 12 ÷ 6 | 2 | Match |
| 3 | Square root of 9 | 3 | Match |
| 4 | 2 squared | 4 | Match |
| 5 | 2 + 3 | 5 | Match |
| 6 | 3 × 2 | 6 | Match |
| 7 | 14 ÷ 2 | 7 | Match |
| 8 | 2 cubed | 8 | Match |
| 9 | 15 − 6 | 9 | Match |
| 10 | Half of 20 | 10 | Match |

The final process exited with code 0 and printed `PASS: all ten numbers present once in order`. This verifies the visible editor state. Reopening the note or checking cloud synchronization was outside the test.
