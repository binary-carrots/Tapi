# Support matrix

Made by `jolt -A:dev run -m support` (generator/dev/support.clj) from the GIR files of gtk4 4.24.2, gio-2.0 2.90.2, gobject-2.0 2.90.2, glib-2.0 2.90.2, libadwaita-1 1.10.0, pango 1.58.3, pangocairo 1.58.3, libsoup-3.0 3.8.1, javascriptcoregtk-6.0 2.54.4, webkitgtk-6.0 2.54.4.

Generated; do not edit. Each callable, signal and property of these GIR
namespaces has one status:

- **implemented**: the generator emits it; for a property, `tapi.property` reads and writes it.
- **understood**: Tapi parses it and can express its C types, but the marshalling it needs is not written yet. The generator skips it and lists it at the end of the generated file.
- **unsupported**: a type in it can't be expressed yet.
- **withheld**: it marshals fine but is deliberately not bound.

Only introspectable items count, deprecated ones included. *Expressible* is
everything but unsupported: it includes understood items, which do not
work yet, so it is not coverage. Properties are judged by their GIR type
(`tapi.property` decides at run time by GType), so their column is a close
estimate. *Types generated* counts the types Tapi ships a namespace
for, of those not left out on purpose (`tapi.scope`); the rest
have nothing that can be bound yet.

## By namespace

| Namespace | Callables implemented | understood | unsupported | withheld | Expressible | Signals implemented | Properties implemented | Types generated |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Gtk-4.0 | 3716 / 3769 (98.6%) | 39 | 0 | 14 | 100.0% | 348 / 352 (98.9%) | 1313 / 1318 (99.6%) | 317 / 317 |
| Gdk-4.0 | 554 / 580 (95.5%) | 12 | 0 | 14 | 100.0% | 35 / 35 (100.0%) | 129 / 129 (100.0%) | 62 / 62 |
| Gsk-4.0 | 315 / 348 (90.5%) | 24 | 1 | 8 | 99.7% | - | 4 / 4 (100.0%) | 53 / 53 |
| Gio-2.0 | 1720 / 1795 (95.8%) | 49 | 0 | 26 | 100.0% | 77 / 79 (97.5%) | 267 / 275 (97.1%) | 156 / 156 |
| GObject-2.0 | 323 / 356 (90.7%) | 19 | 0 | 14 | 100.0% | 3 / 3 (100.0%) | 8 / 8 (100.0%) | 9 / 32 |
| GLib-2.0 | 1449 / 1625 (89.2%) | 74 | 0 | 102 | 100.0% | - | - | 33 / 33 |
| Adw-1 | 1306 / 1310 (99.7%) | 2 | 0 | 2 | 100.0% | 54 / 55 (98.2%) | 533 / 535 (99.6%) | 94 / 94 |
| Pango-1.0 | 417 / 464 (89.9%) | 32 | 0 | 15 | 100.0% | - | 7 / 7 (100.0%) | 31 / 31 |
| PangoCairo-1.0 | 30 / 30 (100.0%) | 0 | 0 | 0 | 100.0% | - | - | 2 / 2 |
| Soup-3.0 | 370 / 408 (90.7%) | 32 | 0 | 6 | 100.0% | 42 / 43 (97.7%) | 73 / 77 (94.8%) | 36 / 36 |
| JavaScriptCore-6.0 | 100 / 113 (88.5%) | 13 | 0 | 0 | 100.0% | 1 / 1 (100.0%) | 6 / 6 (100.0%) | 6 / 6 |
| WebKit-6.0 | 724 / 757 (95.6%) | 8 | 0 | 25 | 100.0% | 72 / 72 (100.0%) | 181 / 181 (100.0%) | 76 / 76 |

## What keeps the rest out

One row per construct: the first one that stops each item, so an item
counts once even if more than one thing in it is missing. The namespace
columns count items (callables, signals and properties together).

| Construct | Status | Items | Gtk | Gdk | Gsk | Gio | GObject | GLib | Adw | Pango | PangoCairo | Soup | JavaScriptCore | WebKit | Examples | Roadmap |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| array of structs | understood | 79 | 15 | 1 | 11 | 22 | 10 | 11 |  | 6 |  |  |  | 3 |  | Backlog: arrays, the rest |
| array held in a GLib.ByteArray | understood | 33 |  |  |  | 2 |  | 31 |  |  |  |  |  |  |  | Backlog: arrays, the rest |
| caller-allocated out parameter | understood | 33 | 1 | 1 | 6 | 12 |  | 5 |  | 8 |  |  |  |  |  | Known limitations: Graphene's SIMD types, opaque structs |
| inout parameter | understood | 30 | 1 | 1 | 2 |  |  | 11 |  | 10 |  | 5 |  |  |  | Backlog: inout parameters |
| callback without user_data | understood | 14 | 4 | 1 |  | 2 | 1 | 4 |  |  |  |  | 2 |  |  | Backlog: callbacks |
| GLib container (HashTable) | understood | 13 |  |  |  |  |  | 2 |  |  |  | 11 |  |  |  | Backlog: GLib containers, the rest |
| array of objects | understood | 12 | 3 | 2 |  | 2 |  |  | 2 |  |  |  | 3 |  |  | Backlog: arrays, the rest |
| callback type without user_data | understood | 11 |  | 2 |  |  | 2 |  |  |  |  |  | 7 |  |  | Backlog: callbacks |
| GLib container (List) | understood | 10 | 1 |  |  | 3 | 1 |  |  | 1 |  | 1 |  | 3 |  | Backlog: GLib containers, the rest |
| array of fundamental values | understood | 10 | 3 |  | 3 |  | 4 |  |  |  |  |  |  |  |  | Backlog: arrays, the rest |
| array held in a GLib.PtrArray | understood | 8 | 1 |  |  | 2 |  |  |  |  |  | 4 | 1 |  |  | Backlog: arrays, the rest |
| array without a length | understood | 6 | 1 | 2 |  | 2 |  | 1 |  |  |  |  |  |  |  | Backlog: arrays, the rest |
| property: Gtk.Expression (fundamental type) | understood | 6 | 5 |  |  |  |  |  | 1 |  |  |  |  |  |  |  |
| property: array of numbers or pointers | understood | 6 |  |  |  | 6 |  |  |  |  |  |  |  |  |  | Backlog: arrays, the rest |
| out parameter holding array of structs | understood | 5 | 1 | 2 |  |  |  |  |  | 1 |  | 1 |  |  |  | Backlog: arrays, the rest |
| string array passed with transfer | understood | 5 |  |  |  |  |  | 4 |  |  |  | 1 |  |  |  | Backlog: arrays, the rest |
| array of numbers or pointers | understood | 4 | 4 |  |  |  |  |  |  |  |  |  |  |  |  | Backlog: arrays, the rest |
| property: callback, scope call | understood | 4 |  |  |  |  |  |  |  |  |  | 4 |  |  |  |  |
| GLib container (SList) | understood | 3 |  |  |  |  |  |  |  |  |  | 3 |  |  |  | Backlog: GLib containers, the rest |
| array of enums or flags | understood | 3 | 3 |  |  |  |  |  |  |  |  |  |  |  |  | Backlog: arrays, the rest |
| fixed-size array | understood | 3 | 1 |  | 2 |  |  |  |  |  |  |  |  |  |  | Backlog: arrays, the rest |
| out parameter holding GLib container (HashTable) | understood | 3 |  |  |  |  |  |  |  |  |  | 3 |  |  |  | Backlog: GLib containers, the rest |
| out parameter holding array of numbers or pointers | understood | 3 |  |  |  |  |  | 2 |  | 1 |  |  |  |  |  | Backlog: arrays, the rest |
| out parameter holding array of objects | understood | 3 |  |  |  |  |  |  |  | 3 |  |  |  |  |  | Backlog: arrays, the rest |
| signal argument: out parameter holding number or pointer | understood | 3 | 2 |  |  |  |  |  | 1 |  |  |  |  |  |  |  |
| GLib container (Tree) | understood | 2 |  |  |  | 2 |  |  |  |  |  |  |  |  |  | Backlog: GLib containers, the rest |
| array of variant values | understood | 2 |  |  |  |  |  | 2 |  |  |  |  |  |  |  | Backlog: arrays, the rest |
| callback type: argument container | understood | 2 |  |  |  |  |  |  |  |  |  | 2 |  |  |  | Backlog: callbacks |
| out parameter holding GLib container (SList) | understood | 2 |  |  |  |  |  |  |  | 1 |  | 1 |  |  |  | Backlog: GLib containers, the rest |
| property: GLib container (List) | understood | 2 |  |  |  | 2 |  |  |  |  |  |  |  |  |  |  |
| signal argument: array of numbers or pointers | understood | 2 |  |  |  | 2 |  |  |  |  |  |  |  |  |  | Backlog: arrays, the rest |
| array of strings | understood | 1 |  |  |  |  | 1 |  |  |  |  |  |  |  |  | Backlog: arrays, the rest |
| array whose length is not an argument of its own | understood | 1 |  |  |  |  |  | 1 |  |  |  |  |  |  |  | Backlog: arrays, the rest |
| out parameter holding GLib container (List) | understood | 1 |  |  |  |  |  |  |  |  |  |  |  | 1 |  | Backlog: GLib containers, the rest |
| out parameter holding array of strings | understood | 1 |  |  |  |  |  |  |  |  |  |  |  | 1 |  | Backlog: arrays, the rest |
| property: ParamSpec | understood | 1 |  |  |  |  |  |  | 1 |  |  |  |  |  |  | Backlog: ParamSpec values |
| signal argument: GLib container (HashTable) | understood | 1 |  |  |  |  |  |  |  |  |  | 1 |  |  |  | Backlog: GLib containers, the rest |
| signal argument: out parameter holding struct | understood | 1 | 1 |  |  |  |  |  |  |  |  |  |  |  |  |  |
| signal argument: string | understood | 1 | 1 |  |  |  |  |  |  |  |  |  |  |  |  |  |
| string array returned with its length | understood | 1 |  |  |  |  |  |  |  | 1 |  |  |  |  |  | Backlog: arrays, the rest |
| type unknown to Tapi | unsupported | 1 |  |  | 1 |  |  |  |  |  |  |  |  |  | cairo.Path |  |
| the tapi.boxed handle frees its value when collected | withheld | 121 | 13 | 9 | 8 | 14 | 1 | 32 | 2 | 13 |  | 6 |  | 23 |  |  |
| GHashTable's own API, for raw C pointers | withheld | 46 |  |  |  |  |  | 46 |  |  |  |  |  |  |  |  |
| takes raw C memory and its GDestroyNotify | withheld | 23 |  | 4 |  | 6 |  | 11 |  | 2 |  |  |  |  |  |  |
| its callback gets no user_data | withheld | 5 |  |  |  | 1 |  | 4 |  |  |  |  |  |  |  |  |
| raw gpointer data with no lifetime management | withheld | 5 |  |  |  |  | 5 |  |  |  |  |  |  |  |  |  |
| registers C functions for C data | withheld | 5 |  |  |  |  | 1 | 4 |  |  |  |  |  |  |  |  |
| C writes into its array | withheld | 4 |  |  |  | 2 |  | 2 |  |  |  |  |  |  |  |  |
| reference counting belongs to tapi.ownership; use handles | withheld | 4 |  |  |  |  | 4 |  |  |  |  |  |  |  |  |  |
| WebKit's GIR misspells it: the library exports ..._custom_url_scheme (2.54) | withheld | 2 |  |  |  |  |  |  |  |  |  |  |  | 2 |  |  |
| answers a pointer into its argument | withheld | 2 |  |  |  |  |  | 2 |  |  |  |  |  |  |  |  |
| takes a raw GValue; use tapi.property (prop/get, prop/set!) | withheld | 2 |  |  |  |  | 2 |  |  |  |  |  |  |  |  |  |
| C writes into its array; use a GConverterInputStream | withheld | 1 |  |  |  | 1 |  |  |  |  |  |  |  |  |  |  |
| GIR says transfer=full, but it returns its own argument | withheld | 1 |  | 1 |  |  |  |  |  |  |  |  |  |  |  |  |
| GLib-internal compatibility hook | withheld | 1 |  |  |  |  | 1 |  |  |  |  |  |  |  |  |  |
| an inline C function, for a C scope | withheld | 1 |  |  |  |  |  | 1 |  |  |  |  |  |  |  |  |
| implemented by a loadable module, not by Gio | withheld | 1 |  |  |  | 1 |  |  |  |  |  |  |  |  |  |  |
| its mapping answers a raw pointer | withheld | 1 |  |  |  | 1 |  |  |  |  |  |  |  |  |  |  |
| takes a C marshaller and a C function | withheld | 1 | 1 |  |  |  |  |  |  |  |  |  |  |  |  |  |

A blank Roadmap cell means the construct is not on the roadmap yet.
