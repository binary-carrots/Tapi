(ns tapi.gtk
  "Makes GTK's symbols global in the process, as they are in a C program
  linked against it. Every generated gtk.* and adw.* namespace requires this
  one, so it has run before the first widget is made.

  Jolt opens libraries privately (dlopen without RTLD_GLOBAL). GtkBuilder
  finds a type that is not registered yet by looking its `_get_type`
  function up among the process's global symbols, so a template or a .ui
  file naming such a type would fail: adw.entry-row/new crashed, its
  template using a GSignalGroup."
  (:require [jolt.ffi :as ffi]))

(ffi/defcfn ^:private dlopen "dlopen" [:string :int] :pointer)

(def ^:private now 2)          ; RTLD_NOW
(def ^:private no-load 4)      ; RTLD_NOLOAD: only if already loaded
(def ^:private global 0x100)   ; RTLD_GLOBAL

;; The library's dependencies (GObject, Gio, Gdk, Pango, ...) become global
;; with it. Null when it is not loaded under this name; nothing to do then.
(dlopen "libgtk-4.so.1" (+ now no-load global))
