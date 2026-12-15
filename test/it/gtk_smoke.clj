(ns it.gtk-smoke
  "Integration test against real GTK. Needs a display:

      xvfb-run -a jolt -A:dev run -m it.gtk-smoke"
  (:require [clojure.string :as str]
            [jolt.ffi :as ffi]
            [tapi.boxed :as boxed]
            [tapi.core :as tapi]
            [tapi.object :as obj]
            [tapi.ownership :as own]
            [tapi.property :as prop]
            [tapi.value :as value]
            [tapi.signal :as signal]
            [tapi.variant :as variant]
            [adw.application :as adw-app]
            [adw.application-window :as adw-app-window]
            [adw.header-bar :as header-bar]
            [adw.status-page :as status-page]
            [adw.toast :as toast]
            [adw.toast-overlay :as toast-overlay]
            [adw.toolbar-view :as toolbar-view]
            [gdk.rgba :as rgba]
            [gio.action :as action]
            [gio.application :as gio-app]
            [gio.cancellable :as cancellable]
            [gio.file :as file]
            [gio.application-command-line]
            [gio.simple-action]
            [gobject.binding :as binding]
            [gobject.object :as gobject]
            [gtk.accessible :as accessible]
            [gtk.actionable :as actionable]
            [gtk.application :as gtk-app]
            [gtk.box :as box]
            [gtk.buildable :as buildable]
            [gtk.button :as button]
            [gtk.enums]
            [gtk.native :as native]
            [gtk.root :as root]
            [gtk.widget :as widget]
            [gtk.window :as window]))

(ffi/defcfn gtk-init "gtk_init" [] :void)
(ffi/defcfn emit-by-name "g_signal_emit_by_name" [:pointer :string] :void)
(ffi/defcfn g-error-new-literal "g_error_new_literal" [:uint32 :int :string] :pointer)
(ffi/defcfn g-quark-from-string "g_quark_from_string" [:string] :uint32)
(ffi/defcfn g-type-from-name "g_type_from_name" [:string] :size_t)
(ffi/defcfn main-iteration "g_main_context_iteration" [:pointer :int] :int)
(ffi/defcfn text-tag-new "gtk_text_tag_new" [:pointer] :pointer)
(ffi/defcfn rgba-to-string "gdk_rgba_to_string" [:pointer] :pointer)
(ffi/defcfn font-description-from-string "pango_font_description_from_string" [:string] :pointer)
(ffi/defcfn font-description-to-string "pango_font_description_to_string" [:pointer] :pointer)
(ffi/defcfn font-description-get-type "pango_font_description_get_type" [] :size_t)
(ffi/defcfn text-buffer-new "gtk_text_buffer_new" [:pointer] :pointer)
(ffi/defcfn text-buffer-insert-at-cursor "gtk_text_buffer_insert_at_cursor" [:pointer :string :int] :void)
(ffi/defcfn text-iter-get-type "gtk_text_iter_get_type" [] :size_t)
(ffi/defcfn variant-type-new "g_variant_type_new" [:string] :pointer)
(ffi/defcfn variant-type-gtype "g_variant_type_get_gtype" [] :size_t)
(ffi/defcfn text-iter-get-offset "gtk_text_iter_get_offset" [:pointer] :int)

(defn spin-until
  "Runs the default main context without blocking until (pred) or ~2 s pass."
  [pred]
  (loop [n 0]
    (cond (pred) true
          (> n 200) false
          :else (do (while (pos? (main-iteration 0 0)))
                    (Thread/sleep 10)
                    (recur (inc n))))))

(def results (atom []))
(defn check [label ok? & [detail]]
  (swap! results conj ok?)
  (println (if ok? "PASS" "FAIL") label (if (and (not ok?) detail) (pr-str detail) "")))

(gtk-init)
(own/claim-main-thread!)   ; gtk_init ran here, and no loop runs yet

;; --- Button ---------------------------------------------------------------
(let [b (button/new-with-label "Hello")]
  (check "constructor returns a handle" (obj/object? b) b)
  (check "acquiring its pointer again answers the same handle"
         (identical? b (own/acquire (obj/ptr b))))
  (check "label read back" (= "Hello" (button/label b)) (button/label b))
  (check "chaining returns self" (= b (button/set-label! b "Bye")))
  (check "label updated" (= "Bye" (button/label b)))
  (check "nullable icon-name is nil" (nil? (button/icon-name b)) (button/icon-name b))
  (button/set-has-frame! b false)
  (check "boolean false round-trips" (false? (button/has-frame? b)))
  (button/set-has-frame! b true)
  (check "boolean true round-trips" (true? (button/has-frame? b)))
  (check "child of label button is a handle or nil"
         (let [c (button/child b)] (or (nil? c) (obj/object? c))))
  (button/set-child! b nil)
  (check "set-child! nil accepted" (nil? (button/child b)))

  ;; signals
  (let [calls (atom [])
        id    (button/connect-clicked! b (fn [self] (swap! calls conj self) nil))]
    (check "connect returns a handler id" (and (integer? id) (pos? id)) id)
    (emit-by-name (obj/ptr b) "clicked")
    (emit-by-name (obj/ptr b) "clicked")
    (check "clicked handler ran twice with the button's own handle"
           (and (= 2 (count @calls)) (every? #(identical? b %) @calls)) @calls)
    (signal/disconnect! b id)))

;; --- Window ---------------------------------------------------------------
(let [w (window/new)]
  (window/set-title! w "Jolt")
  (check "title round-trips" (= "Jolt" (window/title w)) (window/title w))
  (window/set-title! w nil)
  (check "nil title accepted" (nil? (window/title w)) (window/title w))
  (window/set-default-size! w 640 480)
  (check "get-default-size returns [w h]" (= [640 480] (window/get-default-size w))
         (window/get-default-size w))
  (window/set-decorated! w false)
  (check "decorated? false" (false? (window/decorated? w)))
  (let [b (button/new-with-label "x")]
    (window/set-child! w b)
    (check "window child is the button's own handle" (identical? b (window/child w)) (window/child w))
    (window/set-child! w nil)
    (window/set-child! w (obj/ptr b))
    (check "a raw pointer is accepted as an argument" (identical? b (window/child w))))
  (let [seen (atom nil)]
    (window/connect-close-request! w (fn [self] (reset! seen self) false))
    (window/present! w)
    (window/close! w)
    (check "close-request handler ran and returned false" (= w @seen) @seen)))

;; --- Inheritance: gtk.widget functions on Button and Window handles ---------
(let [b (button/new-with-label "inherit")]
  (check "a widget command on a button returns the button's handle"
         (identical? b (widget/set-visible! b false)))
  (check "widget getter reads it back" (false? (widget/visible? b)))
  (widget/set-name! b "my-button")
  (check "widget name on a button" (= "my-button" (widget/name b)) (widget/name b))
  (widget/add-css-class! b "suggested-action")
  (check "css class via widget" (widget/has-css-class? b "suggested-action"))
  (check "button and widget functions mix in one -> chain"
         (= "chained" (-> b
                          (button/set-label! "chained")
                          (widget/set-tooltip-text! "tip")
                          (button/label))))
  (let [shown (atom nil)]
    (widget/connect-show! b (fn [self] (reset! shown self)))
    (widget/set-visible! b true)
    (check "widget signal on a button gets the button's handle" (identical? b @shown) @shown))
  (let [w (window/new)]
    (window/set-child! w b)
    (check "parent of the child is the window's handle" (identical? w (widget/parent b)) (widget/parent b))
    (check "root (an interface return) is the window's handle" (identical? w (widget/root b)) (widget/root b))
    (check "is-ancestor? across Button and Window" (widget/is-ancestor? b w))
    (check "widget functions on a window" (identical? w (widget/set-size-request! w 100 50)))
    (window/destroy! w)))

;; --- Interfaces: their functions on Button and Window handles --------------
(let [b (button/new-with-label "iface")
      w (window/new)]
  (check "accessible role of a button is :button"
         (= :button (accessible/accessible-role b)) (accessible/accessible-role b))
  (check "accessible role of a window is :window"
         (= :window (accessible/accessible-role w)) (accessible/accessible-role w))
  (check "an actionable command on a button returns the button's handle"
         (identical? b (actionable/set-action-name! b "app.quit")))
  (check "action name reads back" (= "app.quit" (actionable/action-name b)) (actionable/action-name b))
  (check "a button made in code has no buildable id"
         (nil? (buildable/buildable-id b)) (buildable/buildable-id b))
  (check "interface, class and widget functions mix in one -> chain"
         (= "app.mixed" (-> b
                            (button/set-label! "mixed")
                            (actionable/set-action-name! "app.mixed")
                            (widget/set-tooltip-text! "tip")
                            (actionable/action-name))))
  (check "an action name with no such action makes the button insensitive"
         (false? (widget/is-sensitive? b)))
  (actionable/set-action-name! b nil)
  (check "nil clears the action name" (nil? (actionable/action-name b)) (actionable/action-name b))
  (let [b (button/new-with-label "focus me")]   ; sensitive, unlike the one above
    (window/set-child! w b)
    (check "an interface return used as an interface argument: widget/root then root/display"
           (identical? (root/display w) (root/display (widget/root b))))
    (window/present! w)
    ;; until the window is active, set_focus only records the initial focus
    (check "window becomes active" (spin-until #(window/is-active? w)))
    (root/set-focus! w b)
    (check "root focus is the button's own handle" (identical? b (root/focus w)) (root/focus w)))
  (check "root/display on a window is a handle" (obj/object? (root/display w)) (root/display w))
  (let [s (native/surface w)]
    (check "native surface of a presented window is a handle" (obj/object? s) s)
    (check "native/get-for-surface answers the window's own handle"
           (identical? w (native/get-for-surface s)) (native/get-for-surface s)))
  (check "native renderer is a handle" (obj/object? (native/renderer w)) (native/renderer w))
  (window/destroy! w))

;; --- GObject.Object -------------------------------------------------------
(let [w      (window/new)
      titles (atom [])
      any    (atom 0)]
  (gobject/connect-notify! w :title (fn [self _prop] (swap! titles conj (window/title self))))
  (gobject/connect-notify! w (fn [_ _] (swap! any inc)))
  (window/set-title! w "one")
  (check "notify::title fires with the new value" (= ["one"] @titles) @titles)
  (widget/set-tooltip-text! w "tip")
  (check "the detail filters: another property does not fire notify::title" (= ["one"] @titles) @titles)
  (check "notify with no detail fires for every property" (<= 2 @any) @any)
  (check "freeze-notify! chains" (identical? w (gobject/freeze-notify! w)))
  (window/set-title! w "two")
  (window/set-title! w "three")
  (check "frozen: nothing delivered yet" (= ["one"] @titles) @titles)
  (gobject/thaw-notify! w)
  (check "thawed: one notification for the queued change" (= ["one" "three"] @titles) @titles)
  (gobject/notify! w :title)
  (check "notify! emits by hand, property named by keyword" (= ["one" "three" "three"] @titles) @titles)
  (check "a handle is not floating" (false? (gobject/is-floating? w)))
  (window/destroy! w))

(let [b  (button/new-with-label "start")
      w  (window/new)
      bd (gobject/bind-property b :label w :title #{:sync-create})]
  (check "bind-property answers a Binding handle" (obj/object? bd) bd)
  (check "sync-create copies the value at once" (= "start" (window/title w)) (window/title w))
  (button/set-label! b "moved")
  (check "the binding follows the source" (= "moved" (window/title w)) (window/title w))
  (check "binding knows its properties, as keywords"
         (= [:label :title] [(binding/source-property bd) (binding/target-property bd)])
         [(binding/source-property bd) (binding/target-property bd)])
  (check "dup-source answers the source's own handle" (identical? b (binding/dup-source bd)))
  (check "flags read back as a set" (= #{:sync-create} (binding/flags bd)) (binding/flags bd))
  (binding/unbind! bd)
  (button/set-label! b "after")
  (check "after unbind! the target stays put" (= "moved" (window/title w)) (window/title w))
  (window/destroy! w))

;; --- Enums and flags ------------------------------------------------------
(let [b (button/new-with-label "align me")]
  (check "an enum setter takes a keyword and chains" (identical? b (widget/set-halign! b :center)))
  (check "an enum getter answers a keyword" (= :center (widget/halign b)) (widget/halign b))
  (widget/set-halign! b 1)   ; GTK_ALIGN_START, as a raw integer
  (check "an integer is accepted as is" (= :start (widget/halign b)) (widget/halign b))
  (let [e (try (widget/set-halign! b :middle) nil (catch Exception e e))]
    (check "an unknown keyword throws with the enum's name"
           (= {:type :tapi/unknown-enum :enum "GtkAlign" :value :middle}
              (some-> e ex-data (select-keys [:type :enum :value]))) e))
  (let [e (try (widget/set-halign! b :centre) nil (catch Exception e e))]
    (check "a misspelt keyword suggests the member" (= :center (:did-you-mean (ex-data e))) e))
  (check "flags come back as a set" (set? (widget/state-flags b)) (widget/state-flags b))
  (widget/set-state-flags! b #{:active :selected} false)
  (check "a set of flags goes in"
         (every? (widget/state-flags b) [:active :selected]) (widget/state-flags b))
  (widget/unset-state-flags! b :selected)
  (check "one keyword is a set of one"
         (and ((widget/state-flags b) :active) (not ((widget/state-flags b) :selected)))
         (widget/state-flags b))
  (let [seen (atom nil)]
    (widget/connect-state-flags-changed! b (fn [_ old] (reset! seen old)))
    (widget/set-state-flags! b #{:prelight} false)
    (check "a signal's flags argument arrives as a set"
           (and (set? @seen) (contains? @seen :active)) @seen))
  (let [seen (atom nil)]
    (widget/connect-direction-changed! b (fn [_ old] (reset! seen old)))
    (widget/set-direction! b (if (= :rtl (widget/direction b)) :ltr :rtl))
    (check "a signal's enum argument arrives as a keyword" (contains? #{:ltr :rtl :none} @seen) @seen)))

;; --- Properties -----------------------------------------------------------
(let [b (button/new-with-label "Hi")
      w (window/new)]
  (check "string property" (= "Hi" (prop/get b :label)) (prop/get b :label))
  (prop/set! b :label "There")
  (check "string set through a property shows in the accessor" (= "There" (button/label b)))
  (check "double property" (== 1.0 (prop/get b :opacity)) (prop/get b :opacity))
  (prop/set! b :opacity 0)   ; GTK keeps 8 bits of opacity, so 0 reads back exactly
  (check "double set from an integer" (== 0.0 (widget/opacity b)) (widget/opacity b))
  (prop/set! b :halign :center)
  (check "enum property is the generated keyword" (= :center (prop/get b :halign) (widget/halign b)))
  (prop/set! b :css-classes ["flat" "pill"])
  (check "GStrv property is a vector of strings" (= ["flat" "pill"] (prop/get b :css-classes))
         (prop/get b :css-classes))
  (check "GStrv set shows in the accessor" (widget/has-css-class? b "pill"))
  (prop/set! w :child b :default-width 300 :title "Props")
  (check "object property answers the canonical handle" (identical? b (prop/get w :child)))
  (check "int and string pairs in one prop/set!"
         (= [300 "Props"] [(prop/get w :default-width) (window/title w)]))
  (check "a property of an interface (GtkAccessible)" (= :button (prop/get b :accessible-role))
         (prop/get b :accessible-role))
  (let [e (try (prop/set! b :valign :center :halign :centre) nil (catch Exception e e))]
    (check "prop/set! names the pair that failed"
           (= [:halign "GtkButton" :center] ((juxt :property :object :did-you-mean) (ex-data e)))
           e))
  (check "the ParamSpec's own range is checked (margin-top is 0 to 32767)"
         (= [0 32767] ((juxt :min :max)
                       (ex-data (try (prop/set! b :margin-top 40000) nil (catch Exception e e))))))
  (check "a double range too (opacity is 0 to 1)"
         (= [0.0 1.0] ((juxt :min :max)
                       (ex-data (try (prop/set! b :opacity 2) nil (catch Exception e e))))))
  (check "a GStrv wants a collection, not one string"
         (= :tapi/bad-property-value
            (:type (ex-data (try (prop/set! b :css-classes "flat") nil (catch Exception e e))))))
  (check "prop/names includes inherited and interface properties"
         (every? (set (prop/names b)) [:label :opacity :accessible-role :action-name]))
  (let [seen (atom [])]
    (gobject/connect-notify! w (fn [_ prop] (swap! seen conj prop)))
    (prop/set! w :title "Again")
    (check "a notify handler gets the property's name as a keyword" (boolean (some #{:title} @seen)) @seen)
    (check "prop/names names properties the way notify does"
           (every? (set (prop/names w)) @seen) @seen)))

;; --- Boxed properties -------------------------------------------------------
(defn- take-str [p] (tapi/take-string p))

(let [t1 (own/adopt (text-tag-new 0))
      t2 (own/adopt (text-tag-new 0))]
  (prop/set! t1 :foreground "red")              ; a string GTK parses into a GdkRGBA
  (let [c (prop/get t1 :foreground-rgba)]
    (check "a boxed property answers a GIBoxed handle"
           (and (boxed/boxed? c) (= "GdkRGBA" (boxed/type-name c))) c)
    (check "the handle holds the value" (= "rgb(255,0,0)" (take-str (rgba-to-string (boxed/ptr c)))))
    (prop/set! t2 :foreground-rgba c)
    (check "a boxed handle goes into a property of its type"
           (= "rgb(255,0,0)" (take-str (rgba-to-string (boxed/ptr (prop/get t2 :foreground-rgba)))))))
  (prop/set! t2 :foreground-rgba nil)
  (check "nil sets NULL, and NULL reads back as nil" (nil? (prop/get t2 :foreground-rgba)))
  (let [fd (boxed/adopt (font-description-get-type) (font-description-from-string "Sans Bold 12"))]
    (prop/set! t1 :font-desc fd)
    (check "a PangoFontDescription made by hand goes in (GLib copies it)"
           (= "Sans Bold 12" (take-str (font-description-to-string (boxed/ptr (prop/get t1 :font-desc)))))))
  (let [e (try (prop/set! t2 :foreground-rgba (prop/get t1 :font-desc)) nil (catch Exception e (ex-data e)))]
    (check "a boxed value of the wrong type names both types"
           (= [:tapi/bad-property-value "GdkRGBA"] ((juxt :type :value-type) e)) e))
  (check "a boxed property wants a handle, not a string"
         (= :tapi/bad-property-value
            (:type (ex-data (try (prop/set! t2 :foreground-rgba "red") nil (catch Exception e e))))))
  (let [c (prop/get t1 :foreground-rgba)
        d (rgba/copy c)]
    (check "generated record functions take and return boxed handles"
           (and (boxed/boxed? d) (not= (boxed/ptr c) (boxed/ptr d))
                (rgba/equal c d) (rgba/is-opaque? d) (= "rgb(255,0,0)" (rgba/to-string d)))
           [c d]))
  (own/collect!)
  (check "collected boxed handles are freed without trouble" true))

(let [buf  (own/adopt (text-buffer-new 0))
      seen (atom nil)]
  (signal/connect! buf "insert-text"
                   (signal/sig {:args [{:ffi :pointer :marshal :record :gtype (text-iter-get-type)}
                                       {:ffi :pointer :marshal :none}
                                       {:ffi :int :marshal :none}]
                                :ret {:ffi :void :marshal :none}})
                   ;; an iterator is only valid until the buffer changes: read it here
                   (fn [_ iter _ _] (reset! seen [iter (text-iter-get-offset (boxed/ptr iter))])))
  (text-buffer-insert-at-cursor (obj/ptr buf) "abc" -1)
  (let [[iter offset] @seen]
    (check "a boxed signal argument arrives as a handle that owns a copy"
           (and (boxed/boxed? iter) (= "GtkTextIter" (boxed/type-name iter)) (= 0 offset))
           @seen)))

(let [tables  (for [[_ v] (ns-publics 'gtk.enums)
                    :let [tbl @v t (g-type-from-name (:c-type tbl))]
                    :when (pos? t)]
                [tbl (value/table t)])
      differ  (remove (fn [[a b]] (= (select-keys a [:->c :bits]) (select-keys b [:->c :bits]))) tables)]
  (check (str "runtime enum tables match gtk.enums (" (count tables) " registered types)")
         (and (< 20 (count tables)) (empty? differ))
         (map (comp :c-type first) differ)))

;; --- Argument checks in generated functions ---------------------------------
(defn- arg-error [f] (try (f) nil (catch Exception e e)))

(let [b (button/new-with-label "Args")]
  (let [e (arg-error #(widget/set-margin-top! b "10"))]
    (check "a string for a gint names the function, the parameter and what it got"
           (and (= {:type :tapi/bad-argument :function 'gtk.widget/set-margin-top! :param :margin
                    :expected "an integer (gint)" :value "10"}
                   (ex-data e))
                (= "gtk.widget/set-margin-top!: margin must be an integer (gint), got the string \"10\""
                   (ex-message e)))
           e))
  (let [e (arg-error #(widget/set-margin-top! b 2147483648))]
    (check "a value the FFI would wrap is refused with the bound it broke, and nothing is set"
           (and (= "gtk.widget/set-margin-top!: margin must be at most 2147483647 (gint), got 2147483648"
                   (ex-message e))
                (= [-2147483648 2147483647] ((juxt :min :max) (ex-data e)))
                (= 0 (widget/margin-top b)))
           e))
  (widget/set-opacity! b 1)
  (check "an integer is accepted for a gdouble" (== 1.0 (widget/opacity b)) (widget/opacity b))
  (check "nil for a non-nullable string is an error, not a NULL in C"
         (= [:tapi/bad-argument :css-class] ((juxt :type :param) (ex-data (arg-error #(widget/add-css-class! b nil))))))
  (check "nil self is named"
         (= "gtk.widget/set-visible!: self must be a GtkWidget, got nil"
            (ex-message (arg-error #(widget/set-visible! nil true)))))
  (check "nullable arguments still take nil" (nil? (button/child (button/set-child! b nil)))))

;; --- Type checks in generated functions --------------------------------------
(let [b  (button/new-with-label "Typed")
      bx (box/new :vertical 0)
      w  (window/new)
      msg #(ex-message (arg-error %))]
  (let [e (arg-error #(box/append! w b))]
    (check "a window where a box is expected names the type it got"
           (and (= "gtk.box/append!: self must be a GtkBox, got a GtkWindow handle" (ex-message e))
                (= {:type :tapi/bad-argument :function 'gtk.box/append! :param :self
                    :expected "a GtkBox" :value w}
                   (ex-data e)))
           e))
  (check "and nothing reached GTK" (nil? (widget/parent b)) (widget/parent b))
  (check "an object that is not a widget is refused as a child"
         (= "gtk.box/append!: child must be a GtkWidget, got a GSimpleAction handle"
            (msg #(box/append! bx (gio.simple-action/new "x" nil)))))
  (check "a subclass passes: a button is a widget"
         (identical? bx (widget/parent (do (box/append! bx b) b))))
  (check "an interface: a button is actionable, a box is not"
         (and (= "app.go" (actionable/action-name (actionable/set-action-name! b "app.go")))
              (= "gtk.actionable/set-action-name!: self must be a GtkActionable, got a GtkBox handle"
                 (msg #(actionable/set-action-name! bx "app.go")))))
  (check "a raw pointer of the right type passes"
         (= "Raw" (button/label (button/set-label! (obj/ptr b) "Raw"))))
  (check "a raw pointer of the wrong type is named by its type"
         (= "gtk.box/append!: self must be a GtkBox, got a pointer to a GtkWindow"
            (msg #(box/append! (obj/ptr w) b))))
  (check "a small integer is never taken for a pointer"
         (= "gtk.box/append!: child must be a GtkWidget, got 6" (msg #(box/append! bx 6))))
  (check "a string is refused" (= "gtk.box/append!: child must be a GtkWidget, got the string \"b\""
                                  (msg #(box/append! bx "b"))))
  (check "a nullable object takes nil, and still checks anything else"
         (and (nil? (window/child (window/set-child! w nil)))
              (= "gtk.window/set-child!: child must be a GtkWidget, got a GSimpleAction handle"
                 (msg #(window/set-child! w (gio.simple-action/new "y" nil))))))
  (check "one function on alternating types keeps answering correctly"
         (every? true? (for [i (range 20)]
                         (let [x (if (even? i) b bx)]
                           (= i (widget/margin-top (widget/set-margin-top! x i)))))))
  (box/remove! bx b))

;; --- GError ---------------------------------------------------------------
(let [slot (ffi/alloc :pointer)]
  (ffi/write slot :pointer (g-error-new-literal (g-quark-from-string "demo-error") 7 "boom"))
  (let [e (try (tapi/check-error! slot) nil (catch Exception e e))]
    (check "GError becomes ex-info with message" (= "boom" (ex-message e)) e)
    (check "ex-data has domain and code"
           (= {:type :tapi/gerror :domain "demo-error" :code 7} (ex-data e)) (some-> e ex-data)))
  (ffi/free slot))
(let [slot (ffi/alloc :pointer)]
  (check "no error leaves check-error! quiet" (nil? (tapi/check-error! slot)))
  (ffi/free slot))

;; --- String arrays ----------------------------------------------------------
(let [b (button/new-with-label "x")]
  (check "set-css-classes! takes a vector and chains" (identical? b (widget/set-css-classes! b ["flat" "pill"])))
  (check "css-classes reads them back as a vector (transfer=full, freed)"
         (= ["flat" "pill"] (widget/css-classes b)) (widget/css-classes b))
  (check "an empty vector clears them" (= [] (widget/css-classes (widget/set-css-classes! b []))))
  (check "one string is not a string array"
         (= :tapi/bad-argument
            (:type (ex-data (try (widget/set-css-classes! b "flat") nil (catch Exception e e)))))))

;; --- Gtk.Application ----------------------------------------------------------
(let [app       (gtk-app/new "org.cljgi.Smoke" #{:non-unique})
      started   (atom 0)
      activated (atom [])
      shut-down (atom 0)]
  (check "set-accels-for-action! takes a vector and chains"
         (identical? app (gtk-app/set-accels-for-action! app "app.quit" ["<Control>q" "<Control>w"])))
  (check "get-accels-for-action answers a vector"
         (= ["<Control>q" "<Control>w"] (gtk-app/get-accels-for-action app "app.quit"))
         (gtk-app/get-accels-for-action app "app.quit"))
  (check "get-actions-for-accel finds the action"
         (= ["app.quit"] (gtk-app/get-actions-for-accel app "<Control>q"))
         (gtk-app/get-actions-for-accel app "<Control>q"))
  (gio-app/connect-startup! app (fn [_] (swap! started inc)))
  (gio-app/connect-shutdown! app (fn [_] (swap! shut-down inc)))
  (gio-app/connect-activate!
   app
   (fn [a]
     (let [w (window/new)]
       (gtk-app/add-window! a w)
       (swap! activated conj {:same-app? (identical? app a)
                              :window-app? (identical? app (window/application w))})
       (window/destroy! w)
       (gio-app/quit! a))))
  (let [status (gio-app/run app ["smoke"])]
    (check "run returns the exit status" (= 0 status) status)
    (check "startup and shutdown ran once" (= [1 1] [@started @shut-down]) [@started @shut-down])
    (check "activate ran once, with the application's own handle"
           (= [{:same-app? true :window-app? true}] @activated) @activated))
  (check "argv must be strings"
         (= :tapi/bad-argument
            (:type (ex-data (try (gio-app/run app ["smoke" :x]) nil (catch Exception e e)))))))

(let [run-cl (fn [id f]
               (let [app (doto (gtk-app/new id #{:non-unique :handles-command-line})
                           (gio-app/connect-command-line! f))]
                 (gio-app/run app ["smoke" "a" "b"])))
      seen   (atom nil)]
  (check "a command-line handler's integer is the exit status, and it gets argv"
         (= 7 (run-cl "org.cljgi.SmokeCl" (fn [_ cl] (reset! seen (gio.application-command-line/arguments cl)) 7))))
  (check "ApplicationCommandLine arguments, program name first" (= ["smoke" "a" "b"] @seen) @seen)
  (let [errors (atom []) old @signal/on-error]
    (reset! signal/on-error (fn [sig e] (swap! errors conj [sig (:type (ex-data e))])))
    (let [status (run-cl "org.cljgi.SmokeCl2" (fn [_ _] nil))]
      (reset! signal/on-error old)
      (check "nil from a gint handler is reported, and C gets 0 instead of a crash"
             (and (= 0 status) (= [["command-line" :tapi/bad-return]] @errors))
             [status @errors]))))

;; --- Adw ----------------------------------------------------------------------
(let [app  (adw-app/new "org.cljgi.SmokeAdw" #{:non-unique})
      seen (atom {})]
  (gio-app/connect-activate!
   app
   (fn [a]
     (let [page    (doto (status-page/new)
                     (status-page/set-title! "Title")
                     (status-page/set-description! "Description"))
           overlay (doto (toast-overlay/new) (toast-overlay/set-child! page))
           tv      (doto (toolbar-view/new)
                     (toolbar-view/add-top-bar! (header-bar/new))
                     (toolbar-view/set-content! overlay))
           w       (doto (adw-app-window/new a) (adw-app-window/set-content! tv))
           t       (doto (toast/new "Message sent")
                     (toast/set-button-label! "Undo")
                     (toast/set-timeout! 0)
                     (toast/connect-button-clicked! (fn [self] (swap! seen assoc :clicked (toast/title self))))
                     (toast/connect-dismissed! (fn [_] (swap! seen update :dismissed (fnil inc 0)))))]
       (swap! seen assoc
              :content    (identical? tv (adw-app-window/content w))
              :overlay    (identical? page (toast-overlay/child overlay))
              :page       [(status-page/title page) (status-page/description page)]
              :window-app (identical? a (window/application w))
              :button     (toast/button-label t))
       (toast-overlay/add-toast! overlay t)
       (emit-by-name (obj/ptr t) "button-clicked")
       (toast/dismiss! t)
       (window/destroy! w)
       (gio-app/quit! a))))
  (check "an Adw.Application runs" (= 0 (gio-app/run app ["smoke"])))
  (check "ApplicationWindow content and ToastOverlay child answer the same handles"
         (and (:content @seen) (:overlay @seen)) @seen)
  (check "StatusPage reads back its title and description"
         (= ["Title" "Description"] (:page @seen)) (:page @seen))
  (check "adw-app-window/new attaches the window to the application" (:window-app @seen) @seen)
  (check "a toast's button label reads back" (= "Undo" (:button @seen)) @seen)
  (check "a toast's button-clicked reaches its handler with the toast's handle"
         (= "Message sent" (:clicked @seen)) @seen)
  (check "dismiss! fires dismissed once" (= 1 (:dismissed @seen)) @seen))

;; Out parameters holding strings: C writes a char* we read back, freeing
;; it when it is ours (transfer=full)
(let [path (str "/tmp/tapi-smoke-" (System/currentTimeMillis) ".txt")]
  (spit path "hello")
  (try
    (let [[bytes etag] (file/load-bytes (file/new-for-path path))]
      (check "load-bytes answers the contents and an etag string (transfer=full out)"
             (boolean (and (some? bytes) (string? etag) (seq etag))) [bytes etag]))
    (finally (.delete (java.io.File. path)))))
;; Optional arguments by name: a cancelled Cancellable given in the options
;; map reaches C, which answers G_IO_ERROR_CANCELLED
(let [c (doto (cancellable/new) (cancellable/cancel!))
      e (try (file/query-info (file/new-for-path "/") "standard::name" #{} {:cancellable c}) nil
             (catch Exception e e))
      plain (file/query-info (file/new-for-path "/") "standard::name" #{})]
  (check "an options map's :cancellable reaches C (cancelled -> GError)"
         (boolean (some-> e ex-message (str/includes? "cancel"))) (some-> e ex-message))
  (check "without options the call succeeds" (some? plain)))
(let [e (try (file/query-info (file/new-for-path "/") "standard::name" #{} {:cancelable nil}) nil
             (catch Exception e (ex-data e)))]
  (check "a misspelled option is refused" (= :tapi/bad-argument (:type e)) e))

(let [[ok? nm] (action/parse-detailed-name "app.quit")]
  (check "parse-detailed-name answers the action name through an out parameter"
         (and ok? (= "app.quit" nm)) [ok? nm]))
(let [e (try (action/parse-detailed-name "app..quit(") nil (catch Exception e e))]
  (check "a GError still throws when there are string outs" (some? e) e))

;; --- GVariant: action state and parameters, targets, properties ------------
(let [a    (gio.simple-action/new-stateful "count" nil (variant/new "i" 1))
      seen (atom [])]
  (check "a stateful action's state reads back as a handle of its type"
         (and (= "i" (variant/type-string (action/state a))) (= 1 @(action/state a)))
         (action/state a))
  (gio.simple-action/connect-change-state!
   a (fn [self v] (swap! seen conj v) (gio.simple-action/set-state! self v)))
  (action/change-state! a (variant/new "i" 5))
  (check "change-state's handler gets the requested value as a handle"
         (= [(variant/new "i" 5)] @seen) @seen)
  (check "and set-state! takes it" (= 5 @(action/state a)) (action/state a))
  (gio.simple-action/set-state! a (variant/new "i" 7))
  (check "set-state! takes a typed handle" (= 7 @(action/state a)) (action/state a)))
(let [a   (gio.simple-action/new "say" nil)
      got (atom :none)]
  (gio.simple-action/connect-activate! a (fn [_ param] (reset! got param)))
  (action/activate! a nil)
  (check "activate with no parameter: the handler gets nil" (nil? @got) @got))
(let [a   (gio.simple-action/new "pick" (boxed/adopt (variant-type-gtype) (variant-type-new "s")))
      got (atom nil)]
  (gio.simple-action/connect-activate! a (fn [_ param] (reset! got @param)))
  (action/activate! a "blue")
  (check "a Clojure string is a parameter of type s, and reaches the handler"
         (= "blue" @got) @got))
(let [b (button/new)]
  (actionable/set-action-target-value! b {"id" 3})
  (check "an action target set from a map reads back (a{sv})"
         (and (= "a{sv}" (variant/type-string (actionable/action-target-value b)))
              (= {"id" 3} @(actionable/action-target-value b)))
         (actionable/action-target-value b))
  (check "and is the action-target property's value"
         (= (actionable/action-target-value b) (prop/get b :action-target)))
  (prop/set! b :action-target (variant/new "u" 9))
  (check "a typed handle set through the property reads back through the function"
         (= (variant/new "u" 9) (actionable/action-target-value b)))
  (actionable/set-action-target-value! b nil)
  (check "nil clears the target" (nil? (actionable/action-target-value b))))
(let [[ok? nm target] (action/parse-detailed-name "app.zoom(150)")]
  (check "parse-detailed-name's target comes out as a handle (transfer=full out)"
         (and ok? (= "app.zoom" nm) (= (variant/new "i" 150) target)) [ok? nm target]))
(check "print-detailed-name takes a Clojure value (a string target is written ::x)"
       (= "app.go::x" (action/print-detailed-name "app.go" "x"))
       (action/print-detailed-name "app.go" "x"))
(check "and a typed handle"
       (= "app.zoom(150)" (action/print-detailed-name "app.zoom" (variant/new "i" 150)))
       (action/print-detailed-name "app.zoom" (variant/new "i" 150)))
(let [e (try (action/change-state! (gio.simple-action/new "x" nil) nil) nil
             (catch Exception e (ex-data e)))]
  (check "a non-nullable GVariant argument refuses nil" (= :tapi/bad-argument (:type e)) e))

(let [n (count @results) bad (count (remove true? @results))]
  (println (format "\n%d checks, %d failed" n bad))
  (System/exit (if (zero? bad) 0 1)))
