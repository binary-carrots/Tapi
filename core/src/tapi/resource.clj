(ns tapi.resource
  "GResource files: the UI files, icons and CSS of an application in one
  file, compiled as for a C program:

      glib-compile-resources --sourcedir=data data/app.gresource.xml

  and registered before anything asks for what is in it:

      (resource/register! \"data/app.gresource\")

  GTK then finds its contents by their paths there (a class's :template,
  css-provider/load-from-resource!, the icons of an Adw.Application).

  `jolt build` puts the file into the binary, which needs nothing beside
  it. Run from source, it is read each time: compile it again and restart."
  (:require [jolt.ffi :as ffi]
            [tapi.core :as tapi]
            [gio.errors]))

(ffi/defcfn ^:private bytes-new "g_bytes_new" [:pointer :size_t] :pointer)
(ffi/defcfn ^:private bytes-new-take "g_bytes_new_take" [:pointer :size_t] :pointer)
(ffi/defcfn ^:private base64-decode "g_base64_decode" [:string :pointer] :pointer)
(ffi/defcfn ^:private bytes-unref "g_bytes_unref" [:pointer] :void)
(ffi/defcfn ^:private resource-new "g_resource_new_from_data" [:pointer :pointer] :pointer)
(ffi/defcfn ^:private resource-unref "g_resource_unref" [:pointer] :void)
(ffi/defcfn ^:private resources-register "g_resources_register" [:pointer] :void)
(ffi/defcfn ^:private resources-unregister "g_resources_unregister" [:pointer] :void)

(defonce ^:private registered (atom {}))   ; path -> GResource*

(defn- program
  "The running program's file: jolt itself, or a built binary."
  []
  (.getCanonicalPath (java.io.File. "/proc/self/exe")))

(defn- read-file [path]
  (let [f (java.io.File. ^String path)]
    (when-not (.isFile f)
      (throw (ex-info (str "No GResource file " path ". Compile it: glib-compile-resources --sourcedir="
                           (or (.getParent f) ".") " " path ".xml")
                      {:type :tapi/no-resource :path path})))
    (with-open [in (java.io.FileInputStream. f)]
      (.readAllBytes in))))

(defn- register-gbytes!
  "Registers the compiled GResource in GBytes `bytes` (a reference this
  takes) under `path`, in place of one registered under it before."
  [path bytes]
  (let [err (ffi/alloc :pointer)
        r   (try
              (let [r (resource-new bytes err)]
                (tapi/check-error! err)
                r)
              (finally (bytes-unref bytes) (ffi/free err)))
        [old _] (swap-vals! registered assoc path r)]
    (resources-register r)
    (when-let [o (get old path)]
      (resources-unregister o)
      (resource-unref o))
    path))

(defn register-bytes!
  "Registers the compiled GResource in byte-array `contents` under `path`,
  in place of one registered under it before. Answers `path`."
  [path contents]
  (register-gbytes! path (tapi/call-with-bytes contents bytes-new)))   ; copies

(defn- register-base64!
  "register-bytes! for contents in base64, decoded by GLib into memory the
  GBytes then owns. Not by java.util.Base64: Jolt's decoder takes time
  that grows with the square of the length (7 s for 118 KB)."
  [path contents]
  (let [n (ffi/alloc :size_t)]
    (try
      (let [p (base64-decode contents n)]
        (register-gbytes! path (bytes-new-take p (ffi/read n :size_t 0))))
      (finally (ffi/free n)))))

(defn register-embedded!
  "What `register!` expands to: `builder` is the program that compiled the
  call. That is the one running when run from source, and then the file is
  read: Jolt keeps compiled code, with the contents the file had, and does
  not look at the file again."
  [path builder contents]
  (if (= builder (program))
    (register-bytes! path (read-file path))
    (register-base64! path contents)))

(defmacro register!
  "Registers the compiled GResource file at `path`, a literal string,
  relative to the project's folder. See the namespace doc."
  [path]
  (when-not (string? path)
    (throw (ex-info (str "tapi.resource/register! needs a literal path, got " (pr-str path))
                    {:type :tapi/bad-argument :value path})))
  `(register-embedded! ~path ~(program)
                       ~(.encodeToString (java.util.Base64/getEncoder) (read-file path))))
