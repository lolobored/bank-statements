# Closing Banktivity before a run and opening it after

**Why:** a run can only write while Banktivity is closed, and Banktivity syncs when it starts. The
user had to do both by hand.

**What:** the `banktivity-sync` script, before every run that can write (also `--only=prices` and
`--undo-import`):

- asks Banktivity to quit normally if it's open, and waits until its process is gone, 3 minutes at
  most. It's never forced. If it stays open, the run ends before any login and says why.
- opens Banktivity at the end, whatever the result, even if it was closed before. After Ctrl-C
  too, once the jar has finished its last write. The exit code stays the jar's.

A dry run and a rules report only read, and leave Banktivity as it is.

**Approaches:** in the script (chosen: nothing else has to change, and it still runs when the jar
fails), or in the jar (more code, and it can't cover a jar that is killed). The jar keeps its own
check that Banktivity is closed.

**Limit:** the script only opens Banktivity. The sync is Banktivity's own.
