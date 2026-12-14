# Current figures (2026-12-14, a1e2f85)

The same operations in C, Tapi, PyGObject, gjs and java-gi, GTK 4.24.2,
best of 3, fast state throughout (C append + remove 818-834 ns before
each run). Two runs of each, alternated; ranges where they differ:

| Operation                     | C       | Tapi         | PyGObject 3.58.1 | gjs 1.90.2  | java-gi 1.0.0-RC3 |
|-------------------------------|---------|--------------|------------------|-------------|-------------------|
| setter (set_margin_top)       | 5.6 ns  | 39-41 ns     | 501-503 ns       | 210-211 ns  | 49 ns    |
| getter (get_margin_top)       | 5.5 ns  | 34-35 ns     | 445-446 ns       | 200-201 ns  | 33 ns    |
| new button + free             | 17.5 µs | 23.9-24.4 µs | 24.0 µs          | 18.1-18.2 µs| 26.9 µs  |
|   (incl. collection)          |         | 31.5-31.6 µs |                  | 22.7-22.9 µs| 31.5 µs  |
| emit "clicked" -> handler     | 0.15 µs | 1.43-1.52 µs | 0.91 µs          | 1.14-1.15 µs| 1.39 µs  |
| append + remove child (box)   | 0.82 µs | 2.11 µs      | 2.18-2.19 µs     | 1.66-1.71 µs| 0.98 µs  |
| connect a handler             |         | 3.1 µs       | 79-81 µs*        | 3.15 µs     | 11.3 µs  |

(\* PyGObject's handlers piling up on one object, see below.)

Calls are 5x faster than gjs and 12-13x faster than PyGObject, level
with java-gi. Creation is level with PyGObject and java-gi. Emit is the
slowest of the four (Tapi's dispatch inside the callback, not Jolt's
entry). Append + remove is level with PyGObject and gjs; java-gi has no
toggle references, so it pays only GTK's cost and its call.

Run with:

- C: `gcc -O2 dev/bench_c.c -o bench $(pkg-config --cflags --libs gtk4) && ./bench`
- Tapi: `jolt -A:dev run -m bench` (dev/bench.clj)
- PyGObject: `python3 dev/bench_py.py`
- gjs: `gjs -m dev/bench_gjs.js`
- java-gi: `cd dev/javagi && clojure -M:run` (Clojure 1.12, JDK 25)

The sections below are the history, oldest first.

# Binding overhead benchmark (2026-12-08)

The same operations in C, Tapi, PyGObject and gjs, GTK 4.24.2, best of 3:

| Operation                     | C / Vala | Tapi | PyGObject | gjs |
|-------------------------------|----------|--------|-----------|-----|
| setter (set_margin_top)       | 7.5 ns   | 39 ns  | 686 ns    | 314 ns |
| getter (get_margin_top)       | 7.4 ns   | 35 ns  | 605 ns    | 293 ns |
| new button + free             | 23 µs    | 33 µs  | 33 µs     | 33 µs  |
| emit "clicked" -> handler     | 0.2 µs   | 1.8 µs | 1.3 µs    | 1.6 µs |
| append + remove child (box)   | 1.1 µs   | 6.4 µs | 2.9 µs    | 2.4 µs |
| connect a handler             |          | 2.6 µs | 1.6 µs*   | 3.1 µs |

Run with:

- C: `gcc -O2 dev/bench_c.c -o bench $(pkg-config --cflags --libs gtk4) && ./bench`
- Tapi: `jolt -A:dev run -m bench` (dev/bench.clj)
- PyGObject 3.58.1: `python3 dev/bench_py.py`
- gjs 1.90.2: `gjs -m dev/bench_gjs.js`

Notes:

- Loop cost is included: an empty Python loop+call is 38 ns, gjs 3 ns.
- "new button + free" includes collecting the handles for Tapi and gjs
  (both free through their collector).
- \* PyGObject's connect slows as handlers pile up on one object: 1.6 µs
  each for the first 100, 3.2 µs at 1000, 21 µs at 10000. The script's
  82 µs comes from piling up 23,000 handlers. Tapi and gjs stay flat.
- Emit: ~1.55 µs of Tapi's 1.8 µs is Jolt's foreign-callable entry. Tapi's
  own dispatch is ~0.25 µs.
- Append/remove includes two notify::parent callbacks (tree rooting, see
  tapi.ownership), each paying Jolt's callable entry.

## Signal path rewrite (2026-12-08)

Before, each connection built its own foreign-callable with `eval`, and each
emission went through varargs, `apply`, `butlast`, lazy `map` and a handle
lookup. Now one callable per C signature is cached and reused (the handler id
arrives as user_data), and a handler is a fixed-arity function with its
converters chosen at connect time.

| Operation         | before  | after  |
|-------------------|---------|--------|
| emit -> handler   | 2.7 µs  | 1.8 µs |
| connect a handler | 1.28 ms | 2.6 µs |

## Built binary and startup (2026-12-08)

`jolt -A:dev build -m bench` against `jolt -A:dev run -m bench`: calls ~20% faster, emit and
append/remove ~10% faster, creation and connect unchanged. `--opt` and
`--direct-link` measured the same as the default build.

| Operation           | jolt run | binary |
|---------------------|----------|--------|
| setter              | 39 ns    | 31 ns  |
| getter              | 35 ns    | 27 ns  |
| emit -> handler     | 1.8 µs   | 1.6 µs |
| append + remove     | 6.3 µs   | 5.7 µs |

Startup to gtk_init plus one button in a box, process wall time and peak RSS:

| Tapi binary | jolt run       | PyGObject     | gjs           |
|---------------|----------------|---------------|---------------|
| 0.19 s, 125 MB | 0.25 s, 175 MB | 0.15 s, 65 MB | 0.10 s, 67 MB |

## Binary size without eval (2026-12-08)

`connect!` used `eval` to build callables, and an `eval` the build can reach
stops `--closed-world` from tree-shaking. Descriptors now come from the
`tapi.signal/sig` macro, which builds the callable at compile time.
`dev/size_probe.clj` (gtk_init, a button with a clicked handler, a box):

| Build flags                              | with eval | without |
|------------------------------------------|-----------|---------|
| `--opt`                                  | 24.0 MB   | 14.7 MB |
| `--opt --closed-world`                   | 23.9 MB (not shaken) | 11.8 MB |
| `--opt --closed-world --boot small`      | 17.1 MB (not shaken) | 8.7 MB  |

`dev/bench.clj` itself still cannot be tree-shaken (something in its `-main`
resolves vars at run time); that is the bench, not Tapi.

## Argument handles kept across the call (2026-12-11)

Generated calls now wrap the C call in `obj/keep-alive` over their object
and record arguments (and self, except in commands). Best of 3, same tree
with and without it:

| Operation         | without | with   |
|-------------------|---------|--------|
| setter            | 40.8 ns | 39.0 ns |
| getter            | 35.4 ns | 42.1 ns |
| emit -> handler   | 1.99 µs | 1.99 µs |
| append + remove   | 8.0 µs  | 8.2 µs  |
| connect a handler | 2.4 µs  | 2.9 µs  |

Only the getter moved outside run-to-run noise, and property getters
(`glib:get-property`) were then exempted: they only read, so their self
is not kept and get_margin_top is the plain call again. Other methods
that are not commands still pay the ~7 ns. (Connect's three runs
overlap: 2.4-3.0 µs without, 2.9-3.1 µs with.) Append + remove measured
8.0 µs on both sides today, against 6.4 µs on 2026-12-08: the machine,
not this change.

## Releases always queued (2026-12-13)

Every release now goes through the queue and an idle source, including
the ones on GTK's thread (DONE.md, Releases between events). Best of 3,
two runs each, nothing else running, committed tree against the new one:

| Operation                  | queued only on other threads | always queued |
|----------------------------|------------------------------|---------------|
| setter                     | 40.2-41.5 ns | 39.7-40.1 ns |
| getter                     | 34.7-34.8 ns | 35.4-37.6 ns |
| new button + free          | 31.7 µs      | 26.1-26.4 µs |
|   (incl. collection)       | 31.7-32.9 µs | 34.9 µs      |
| emit -> handler            | 1.90-1.93 µs | 1.99 µs      |
| append + remove            | 8.0-8.2 µs   | 8.1 µs       |
| connect a handler          | 2.3-2.9 µs   | 2.6-2.8 µs   |

The release moves out of the free and into the collection (the idle
source runs it), so "new button + free" drops and "incl. collection"
gains about 2-3 µs. An earlier 76 µs reading overlapped a stress run.

## Append + remove regression, bisected (2026-12-13)

Append + remove was 6.4 µs on 2026-12-08 and 8.0 µs at 4422114. Bisected
over the 56 commits between, each commit's own `dev/bench.clj` (bindings
generated in the worktree where they were not committed), best of 2:

- good up to 94a25bc (6.1 µs), bad from 7b6c99f (7.9 µs), "Objects a
  widget holds ... (tapi.holds)". Confirmed twice.
- That commit let a handle have several holders: `holders` values became
  sets, `hosts-of` a `keep` over a map, `root!` and `unroot!` `doseq`s
  over sets. They run on every toggle notification and every
  notify::parent, four times per append + remove.
- Fixed by `reduce`/`reduce-kv` in place of the lazy sequences (8.0 ->
  7.4 µs) and by storing a single holder as a bare pointer, a set only
  for several (-> 6.3-6.5 µs). Behaviour unchanged.

Measuring trap: this machine (governor `powersave`) switches between a
fast and a slow state for minutes at a time, and in the slow one every
Tapi figure rises by about a third (append 8.2 instead of 6.0 µs at the
same commit; new button 36-43 instead of 26-31 µs). Judge a Tapi number
only next to a C run made just before it (C append + remove: ~825 ns in
the fast state), and compare commits alternately, not in two batches.

Today's comparison, fast state, GTK 4.24.2, best of 3 (Tapi before the
fix above; append + remove after it is 6.3-6.5 µs):

| Operation                     | C       | Tapi    | PyGObject 3.58.1 | gjs 1.90.2 |
|-------------------------------|---------|---------|------------------|------------|
| setter (set_margin_top)       | 5.6 ns  | 40 ns   | 514 ns           | 211 ns     |
| getter (get_margin_top)       | 5.5 ns  | 35 ns   | 462 ns           | 203 ns     |
| new button + free             | 17.6 µs | 27.3 µs | 24.7 µs          | 18.8 µs    |
|   (incl. collection)          |         | 37.2 µs |                  | 23.7 µs    |
| emit "clicked" -> handler     | 0.15 µs | 2.05 µs | 0.92 µs          | 1.14 µs    |
| append + remove child (box)   | 0.83 µs | 8.1 µs  | 2.2 µs           | 1.7 µs     |
| connect a handler             |         | 2.5 µs  | 87 µs*           | 3.2 µs     |

(\* PyGObject's handlers piling up, as in the first table.)

## java-gi, and where append + remove goes (2026-12-13)

java-gi 1.0.0-RC3 called from Clojure 1.12 on JDK 25 (`dev/javagi`,
`cd dev/javagi && clojure -M:run`), the same operations, counts and
warm-up, fast state (C append + remove 827 ns just before):

| Operation                     | Tapi    | java-gi |
|-------------------------------|---------|---------|
| setter (set_margin_top)       | 40 ns   | 49 ns   |
| getter (get_margin_top)       | 35 ns   | 34.5 ns |
| new button + free             | 27.3 µs | 27.3 µs |
|   (incl. collection)          | 37.2 µs | 33.7 µs |
| emit "clicked" -> handler     | 2.05 µs | 1.39 µs |
| append + remove child (box)   | 6.4 µs  | 0.90 µs |
| connect a handler             | 2.5 µs  | 12.3 µs |

java-gi does not follow a widget's parent, so append + remove is GTK's
own cost plus its call overhead.

Jolt's callback entry is cheap: a C loop calling a foreign-callable with
three pointer arguments costs 120 ns a call, 130 ns with :collect-safe,
150 ns inside a :blocking call. The note above that put ~1.55 µs of emit
on Jolt's entry was wrong: the time is Tapi's work inside its callbacks.

`dev/profile_append.clj` takes append + remove apart (6.1 µs):

| Piece                                                   | Cost        |
|---------------------------------------------------------|-------------|
| GTK (raw FFI, a widget with no handle)                  | 0.84 µs     |
| GLib emitting notify::parent to a handler, x2 (+ entry) | 1.36 µs     |
| Tapi's reroot! inside it, x2                            | ~2.2 µs     |
| toggle notifications, x2 (entry + bookkeeping)          | ~1.4 µs     |
| generated wrapper (checks, keep-alive)                  | ~0.3 µs     |

Of reroot!'s ~0.84 µs called directly, unroot! + root! are 0.5 µs (five
swap!s on maps keyed by pointers); widget-parent's two FFI calls 63 ns.
The toggle fires before GTK sets the parent on append and after it
clears it on remove, so the toggle callback cannot root in the parent.

## No parent rooting, no tapi.holds (2026-12-13)

A handle C holds is now a global root, as in PyGObject, gjs and java-gi:
no `notify::parent` handler per widget, no table of holders (README,
"Cycles through C"). `dev/bench.clj`, fast state, HEAD (5e2e95d) and the
tree run alternately, each next to a C run (C append + remove 823-843 ns
throughout):

| Operation                     | before      | after       |
|-------------------------------|-------------|-------------|
| setter (set_margin_top)       | 40-41 ns    | 39-41 ns    |
| new button + free             | 26.0-26.2 µs| 24.4-24.5 µs|
| emit "clicked" -> handler     | 1.9-2.0 µs  | 1.49-1.54 µs|
| append + remove child (box)   | 6.45-6.77 µs| 2.17-2.19 µs|
| connect a handler             | 2.9-3.1 µs  | 2.9-3.1 µs  |

Append + remove is now GTK's 0.84 µs plus two toggle notifications and
the wrapper: next to gjs (1.7 µs) and PyGObject (2.2 µs). java-gi's 0.90
µs has no toggle references.

Tried first, and dropped: following the parent only for handles that
have handlers, callbacks or class state (and the handles they are rooted
in). A bare widget then appended and removed in 2.6 µs, but one with a
handler still cost 7.5 µs, and it added a rule of its own.
