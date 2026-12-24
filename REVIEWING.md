# Reviewing changes

1. **Apply the patches and read the real code.** A diff of a patch file hides what is around it.
2. **Compare with Paper.** Does a plugin see the same result, the same events and the same errors?
3. **Think about threads.** Which thread runs this, which region owns the data, and can two regions get here at once? Can a pause wait for a thread that itself waits for the pause?
4. **Try it.** Start a server and use the change, with a plugin that has Folia support and one that does not.
5. **Check the tests.** The scores against Paper must not go down, and claims about speed need numbers.

Before merging, ask the author whether it is finished and the others whether somebody is still looking at it.
