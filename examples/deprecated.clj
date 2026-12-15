(ns deprecated
  "Deprecated GTK, on purpose: for checking that clj-kondo and clojure-lsp
  mark it, and that each deprecated function warns once when first called.

      jolt -A:dev run -m deprecated"
  (:require [gio.application :as gio-app]
            [gtk.application :as gtk-app]
            [gtk.cell-renderer-text :as cell-renderer-text]   ; deprecated type
            [gtk.tree-view :as tree-view]                     ; deprecated type
            [gtk.tree-view-column :as tree-view-column]       ; deprecated type
            [gtk.widget :as widget]
            [gtk.window :as window]))

(defn- activate [app]
  (let [view  (doto (tree-view/new)
                (tree-view/append-column
                 (doto (tree-view-column/new)
                   (tree-view-column/set-title! "Deprecated"))))
        _     (cell-renderer-text/new)
        w     (doto (window/new)
                (window/set-application! app)
                (window/set-title! "Deprecated")
                (window/set-default-size! 300 200)
                (window/set-child! view))]
    (widget/hide! w)                ; deprecated function of a live type
    (widget/show! w)))              ; deprecated: use set-visible!

(defn -main [& args]
  (let [app (doto (gtk-app/new "org.cljgi.Deprecated" #{})
              (gio-app/connect-activate! activate))]
    (gio-app/run app (cons "deprecated" args))))
