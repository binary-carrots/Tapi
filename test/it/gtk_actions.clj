(ns it.gtk-actions
  "Actions declared with tapi.action, against real GTK. Needs a display:

      xvfb-run -a jolt -A:dev run -m it.gtk-actions"
  (:require [jolt.ffi :as ffi]
            [tapi.action :as action]
            [tapi.class :as class]
            [tapi.ownership :as own]
            [tapi.variant :as variant]
            [gio.action-group :as action-group]
            [gio.application]
            [gio.simple-action-group :as simple-action-group]
            [gtk.actionable :as actionable]
            [gtk.application :as gtk-app]
            [gtk.application-window :as app-window]
            [gtk.box :as box]
            [gtk.button :as button]
            [gtk.check-button]
            [gtk.widget :as widget]
            [gtk.window :as window]))

(ffi/defcfn gtk-init "gtk_init" [] :void)
(ffi/defcfn emit-by-name "g_signal_emit_by_name" [:pointer :string] :void)
(ffi/defcfn g-weak "g_object_add_weak_pointer" [:pointer :pointer] :void)

(defn track [p]
  (let [s (ffi/alloc :pointer)] (ffi/write s :pointer p) (g-weak p s) s))
(defn alive? [s] (not (ffi/null? (ffi/read s :pointer))))
(defn settle! [] (loop [i 0] (when (and (< i 20) (pos? (own/collect!))) (recur (inc i)))))

(def results (atom []))
(defn check [label ok? & [detail]]
  (swap! results conj (boolean ok?))
  (println (if ok? "PASS" "FAIL") label (if (and (not ok?) detail) (pr-str detail) "")))

(defn thrown [f]
  (try (f) nil (catch Exception e (assoc (ex-data e) :message (ex-message e)))))

(def class-ran (atom []))
(def class-init-saw (atom nil))

(class/defclass Row
  {:parent     (box/gtype)
   :properties {:done :boolean
                :size {:type :int :min 0 :max 100}}
   :actions    {:todo {:delete #(swap! class-ran conj [:delete %])
                       :rename {:parameter :string
                                :on-activate (fn [w s] (swap! class-ran conj [:rename w s]))}
                       :done   {:property :done}
                       :size   {:property :size}}}
   :class-init (fn [klass] (reset! class-init-saw klass))})

(class/defclass BigRow {:parent Row})

;; Not a widget: a document that owns its actions through a group.
(class/defclass Doc {:properties {:title :string}})

(class/defclass NotAWidget
  {:class-init (fn [klass] (action/install-class! klass :x {:y identity}))})

(defn- class-with
  "A Box subclass whose :class-init installs `actions` under :x."
  [type-name actions]
  (class/register! type-name {:parent (box/gtype) :properties {:done :boolean}
                              :class-init #(action/install-class! % :x actions)}))

(gtk-init)
(own/claim-main-thread!)

(def app (gtk-app/new "org.cljgi.ActionsTest" #{:non-unique}))
;; an application answers as an action group once registered (non-unique:
;; no D-Bus name to own)
(gio.application/register app nil)

;; ---------------------------------------------------------------------------
;; An application's actions

(let [ran   (atom [])
      dark  (atom false)
      seen  (atom [])
      theme (atom "light")]
  (check "install! answers its target"
         (identical? app
                     (action/install! app
                       {:add-item {:accels ["<Control>n"] :on-activate #(swap! ran conj :add)}
                        :quit     #(swap! ran conj :quit)
                        :zoom     {:parameter :int :on-activate #(swap! ran conj [:zoom %])}
                        :pick     {:parameter "(si)" :on-activate #(swap! ran conj [:pick %])}
                        :dark     {:state dark :on-change #(swap! seen conj %)}
                        :theme    {:parameter :string :state theme}
                        :off      {:enabled false :on-activate #(swap! ran conj :off)}})))
  (action-group/activate-action! app "add-item" nil)
  (action-group/activate-action! app "quit" nil)
  (check "parameterless actions run their function with no arguments"
         (= [:add :quit] @ran) @ran)
  (reset! ran [])
  (action-group/activate-action! app "zoom" (variant/new "i" 150))
  ;; a plain vector would infer to av: a typed parameter wants a typed handle
  (action-group/activate-action! app "pick" (variant/new "(si)" ["a" 1]))
  (check "a parameter arrives as its Clojure value"
         (= [[:zoom 150] [:pick ["a" 1]]] @ran) @ran)
  (check "the shortcut is set for app.add-item"
         (= ["<Control>n"] (gtk-app/get-accels-for-action app "app.add-item"))
         (gtk-app/get-accels-for-action app "app.add-item"))
  (check "a disabled action is not enabled"
         (false? (action-group/get-action-enabled app "off")))

  ;; a boolean state: activation toggles it (GLib's default), and the atom follows
  (action-group/activate-action! app "dark" nil)
  (check "activating a boolean action toggles it into the atom" (true? @dark) @dark)
  (check "and the action's state" (= true @(action-group/get-action-state app "dark")))
  (reset! dark false)
  (check "swap!ing the atom sets the action's state"
         (= false @(action-group/get-action-state app "dark")))
  (check "on-change saw every change, from both sides" (= [true false] @seen) @seen)

  ;; a radio choice: parameter type = state type, activation sets the state
  (action-group/activate-action! app "theme" "dark")
  (check "a radio action takes its parameter as the state, into the atom"
         (and (= "dark" @theme) (= "dark" @(action-group/get-action-state app "theme")))
         [@theme (action-group/get-action-state app "theme")])
  (set-validator! theme #{"light" "dark"})
  (action-group/change-action-state! app "theme" "neon")
  (check "the atom's validator refuses a change GTK asks for"
         (and (= "dark" @theme) (= "dark" @(action-group/get-action-state app "theme")))
         [@theme (action-group/get-action-state app "theme")])

  (check "qualify names an application's action with app."
         (= "app.add-item" (action/qualify app :add-item)))
  (check "qualify refuses an action that does not exist"
         (= :tapi/bad-action (:type (thrown #(action/qualify app :add-iten))))))

;; ---------------------------------------------------------------------------
;; A window's actions, and a button bound by name

(let [w     (app-window/new app)
      ran   (atom 0)
      btn   (button/new-with-label "go")]
  (action/install! w {:close {:accels ["<Control>w"] :on-activate #(swap! ran inc)}})
  (check "a window's actions are win., with accels through its application"
         (and (= "win.close" (action/qualify w :close))
              (= ["<Control>w"] (gtk-app/get-accels-for-action app "win.close")))
         (gtk-app/get-accels-for-action app "win.close"))
  (window/set-child! w btn)
  (check "set-action! answers the widget" (identical? btn (action/set-action! btn w :close)))
  (check "and names the action" (= "win.close" (actionable/action-name btn)))
  (check "a button named after the action is sensitive" (widget/is-sensitive? btn))
  (emit-by-name (tapi.object/ptr btn) "clicked")
  (check "clicking it runs the action" (= 1 @ran) @ran))

;; ---------------------------------------------------------------------------
;; A widget's own group

(let [outer (box/new :vertical 0)
      inner (button/new-with-label "delete")
      ran   (atom [])]
  (box/append! outer inner)
  (check "install! with a prefix answers the widget"
         (identical? outer (action/install! outer :todo {:delete {:parameter :string
                                                                  :on-activate #(swap! ran conj %)}})))
  (action/set-action! inner outer :todo :delete "milk")
  (emit-by-name (tapi.object/ptr inner) "clicked")
  (check "a button inside the widget reaches the group, with its target"
         (= ["milk"] @ran) @ran)
  (widget/activate-action outer "todo.delete" "bread")
  (check "and so does activate-action on the widget" (= ["milk" "bread"] @ran) @ran)
  (check "qualify checks a widget's action" (= "todo.delete" (action/qualify outer :todo :delete)))
  (action/install! outer :todo {:undo #(swap! ran conj :undo)})
  (check "installing again under a prefix adds to its group"
         (= "todo.delete" (action/qualify outer :todo :delete)))
  (action/set-enabled! outer :todo :delete false)
  (check "set-enabled! on a widget's action makes its button insensitive"
         (false? (widget/is-sensitive? inner)))
  (action/set-enabled! outer :todo :delete true)
  (check "and enabling it again sensitive" (widget/is-sensitive? inner)))

(let [slot  (atom nil)
      ran   (atom 0)
      outer (box/new :vertical 0)]
  ((fn []
     (let [row (box/new :vertical 0)]
       (reset! slot (track (tapi.object/ptr row)))
       ;; the handler does not capture row: one that did would keep it
       ;; alive once removed (README, "Cycles through C")
       (action/install! row :todo {:delete #(swap! ran inc)})
       (box/append! outer row))))
  (settle!)
  (check "a widget with its own group lives in its parent" (alive? @slot))
  (widget/activate-action (widget/first-child outer) "todo.delete" nil)
  (check "and its action runs" (= 1 @ran) @ran)
  (box/remove! outer (widget/first-child outer))
  (settle!)
  (check "and is freed once removed, with its group" (not (alive? @slot))))

(let [stale (atom 0)]
  (dotimes [_ 50]
    (action/install! (box/new :vertical 0) :gone {:x identity}))
  (dotimes [_ 4] (own/collect!))
  (dotimes [_ 200]
    (when-not (thrown #(action/qualify (box/new :vertical 0) :gone :x))
      (swap! stale inc)))
  (check "a freed widget's group is forgotten: a new widget at its address has no actions"
         (zero? @stale) @stale))

;; ---------------------------------------------------------------------------
;; A group owned by an object that is not a widget

(defn- make-doc
  "A Doc whose group (in its state) has save, a stateful dirty and rename."
  [ran]
  (let [doc   (class/new Doc {:title "notes"})
        dirty (atom false)
        group (action/install! (simple-action-group/new)
                {:save   #(do (swap! ran conj [:save doc]) (reset! dirty false))
                 :dirty  {:state dirty}
                 :rename {:parameter :string
                          :on-activate #(swap! (class/state doc) assoc :title %)}})]
    (swap! (class/state doc) assoc :group group :dirty dirty)
    doc))

(let [ran   (atom [])
      doc   (make-doc ran)
      group (:group @(class/state doc))
      outer (box/new :vertical 0)
      btn   (button/new-with-label "save")]
  (check "install! on a group answers the group"
         (action-group/has-action? group "save"))
  (box/append! outer btn)
  (widget/insert-action-group! outer "doc" group)
  (check "set-action! names a group's action by the group, a prefix and the name"
         (and (identical? btn (action/set-action! btn group :doc :save))
              (= "doc.save" (actionable/action-name btn))))
  (emit-by-name (tapi.object/ptr btn) "clicked")
  (check "a button inside the widget the group is inserted into runs it, on the doc"
         (= [[:save doc]] @ran) @ran)
  (check "qualify checks a group's action" (= "doc.save" (action/qualify group :doc :save)))
  (widget/activate-action outer "doc.rename" "plans")
  (check "an action with a parameter reaches the doc's state"
         (= "plans" (:title @(class/state doc))) @(class/state doc))
  (widget/activate-action outer "doc.dirty" nil)
  (check "a stateful action keeps its atom in step" (true? @(:dirty @(class/state doc))))
  (action/set-enabled! group :doc :save false)
  (check "set-enabled! on a group's action makes its button insensitive"
         (false? (widget/is-sensitive? btn)))
  (action/set-enabled! group :doc :save true)
  (check "and enabling it again sensitive" (widget/is-sensitive? btn)))

(let [slot  (atom nil)
      outer (box/new :vertical 0)]
  ((fn []
     (let [doc (make-doc (atom []))]
       (reset! slot (track (tapi.object/ptr doc)))
       (widget/insert-action-group! outer "doc" (:group @(class/state doc))))))
  (settle!)
  (check "a doc whose group is inserted into a widget lives while the widget does"
         (alive? @slot))
  ;; its actions' handlers capture the doc, which keeps the group: a cycle
  ;; through C (the group holds the actions), so once the widget lets the
  ;; group go they stay alive, as in other bindings (README, "Cycles
  ;; through C")
  (widget/insert-action-group! outer "doc" nil))

;; ---------------------------------------------------------------------------
;; Class actions: every instance of a widget class has them

(let [row  (class/new Row)
      row2 (class/new Row)
      del  (button/new-with-label "delete")
      del2 (button/new-with-label "delete")
      size (button/new-with-label "size")]
  (box/append! row del)
  (box/append! row size)
  (box/append! row2 del2)
  (check ":class-init runs too, after :actions" (some? @class-init-saw))
  (widget/activate-action row "todo.delete" nil)
  (check "a class action's handler gets the widget"
         (= [[:delete row]] @class-ran) @class-ran)
  (widget/activate-action row2 "todo.rename" "milk")
  (check "and the parameter's value after it, for each instance"
         (= [:rename row2 "milk"] (last @class-ran)) (last @class-ran))
  (widget/activate-action row "todo.done" nil)
  (check "a boolean property action toggles the property, so the state"
         (true? (:done @(class/state row))) @(class/state row))
  (widget/activate-action row "todo.done" nil)
  (check "and back" (false? (:done @(class/state row))))
  (action/set-action! size row :todo :size 7)
  (emit-by-name (tapi.object/ptr size) "clicked")
  (check "set-action! makes the target with GTK's type for a property action (i for an int)"
         (= 7 (:size @(class/state row))) @(class/state row))
  (check "qualify finds a class action" (= "todo.delete" (action/qualify row :todo :delete)))
  (action/set-action! del row :todo :delete)
  (action/set-action! del2 row2 :todo :delete)
  (action/set-enabled! row :todo :delete false)
  (check "set-enabled! on a class action: this widget's buttons are insensitive"
         (false? (widget/is-sensitive? del)))
  (check "and another instance's are not" (widget/is-sensitive? del2))
  (action/set-enabled! row :todo :delete true)
  (check "enabled again" (widget/is-sensitive? del))
  (action/install! row :todo {:extra #(swap! class-ran conj :extra)})
  (check "a group under the same prefix adds to the class actions"
         (and (= "todo.extra" (action/qualify row :todo :extra))
              (= "todo.delete" (action/qualify row :todo :delete))))
  (widget/activate-action row "todo.delete" nil)
  (check "and the class action still runs" (= [:delete row] (last @class-ran))))

(let [big (class/new BigRow)]
  (widget/activate-action big "todo.delete" nil)
  (check "a subclass inherits the class actions"
         (= [:delete big] (last @class-ran)) (last @class-ran)))

(doseq [[label f pred]
        [["a group action with a class action's name"
          #(action/install! (class/new Row) :todo {:delete identity})
          #(re-find #"has a class action todo.delete already" (:message %))]
         ["class actions on a class that is not a widget's"
          #(class/new NotAWidget)
          #(re-find #"needs a widget class" (:message %))]
         [":actions in defclass on a class that is not a widget's, at once"
          #(class/register! "ItGtkActionsNotAWidget" {:actions {:x {:y identity}}})
          #(re-find #":actions needs a widget class: :parent GObject is not a GtkWidget"
                    (:message %))]
         ["install-class! given something else than a class"
          #(action/install-class! {:gtype 1} :x {:y identity})
          #(re-find #"needs a widget class" (:message %))]
         ["a property action for a property the class does not have"
          #(class/new (class-with "ItGtkActionsNoProp" {:y {:property :gone}}))
          #(re-find #"has no property :gone" (:message %))]
         [":state on a class action"
          #(class/new (class-with "ItGtkActionsState" {:y {:state true}}))
          #(re-find #"their state is a property" (:message %))]
         [":property with :on-activate"
          #(class/new (class-with "ItGtkActionsBoth" {:y {:property :done :on-activate identity}}))
          #(re-find #"takes no :on-activate or :parameter" (:message %))]
         ["a class action with nothing to do"
          #(class/new (class-with "ItGtkActionsNothing" {:y {:parameter :int}}))
          #(re-find #"needs :on-activate or :property" (:message %))]
         [":actions that is not a map of prefix -> actions"
          #(class/register! "ItGtkActionsShape" {:parent (box/gtype) :actions {:delete identity}})
          #(re-find #"map of prefix -> actions" (:message %))]]]
  (let [e (thrown f)]
    (check (str "refused: " label) (and e (pred e)) e)))

;; ---------------------------------------------------------------------------
;; set-action!: the action's own parameter type, and clearing

(let [zoom (atom nil)
      b    (button/new-with-label "zoom")
      c    (gtk.check-button/new-with-label "b")
      w    (app-window/new app)]
  ;; app. actions reach widgets inside one of the application's windows
  (window/set-child! w (doto (box/new :vertical 0) (box/append! b) (box/append! c)))
  (action/install! app {:zoom2 {:parameter :int :on-activate #(reset! zoom %)}
                        :mode  {:parameter :string :state "a"}})
  (action/set-action! b app :zoom2 150)
  (check "a plain integer target is made with the action's type (i, not x)"
         (= "i" (variant/type-string (actionable/action-target-value b)))
         (actionable/action-target-value b))
  (emit-by-name (tapi.object/ptr b) "clicked")
  (check "and clicking activates with it" (= 150 @zoom) @zoom)
  (do
    (action/set-action! c app :mode "b")
    (check "a radio check button is inactive while the state differs"
           (false? (gtk.check-button/active? c)))
    (action-group/change-action-state! app "mode" "b")
    (check "and active once the state is its target" (gtk.check-button/active? c)))
  (action/set-action! b app :quit)
  (check "switching to an action without a parameter drops the target"
         (and (= "app.quit" (actionable/action-name b)) (nil? (actionable/action-target-value b))))
  (action/set-action! b nil)
  (check "nil clears the action and the target"
         (and (nil? (actionable/action-name b)) (nil? (actionable/action-target-value b))))
  (action/set-enabled! app :zoom2 false)
  (check "set-enabled! on an application's action"
         (false? (action-group/get-action-enabled app "zoom2"))))

;; ---------------------------------------------------------------------------
;; Mistakes

(doseq [[label f pred]
        [["an unknown key, with a guess"
          #(action/install! app {:x {:on-activat identity}})
          #(= :on-activate (:did-you-mean %))]
         ["a bad action name" #(action/install! app {"app.x" identity}) #(= :tapi/bad-action (:type %))]
         ["a bad parameter type" #(action/install! app {:x {:parameter :integer :on-activate identity}})
          #(= :tapi/bad-action (:type %))]
         ["a bad type string" #(action/install! app {:x {:parameter "ii" :on-activate identity}})
          #(= :tapi/bad-action (:type %))]
         ["a state with no type to infer" #(action/install! app {:x {:state []}})
          #(= :tapi/bad-action (:type %))]
         ["accels on a widget group" #(action/install! (box/new :vertical 0) :p {:x {:accels ["a"] :on-activate identity}})
          #(= :tapi/bad-action (:type %))]
         ["accels with a parameter" #(action/install! app {:x {:parameter :int :accels ["<Control>z"] :on-activate identity}})
          #(= :tapi/bad-action (:type %))]
         ["a widget without a prefix" #(action/install! (box/new :vertical 0) {:x identity})
          #(re-find #"give a prefix" (:message %))]
         ["a prefix with a dot" #(action/install! (box/new :vertical 0) "a.b" {:x identity})
          #(= :tapi/bad-action (:type %))]
         ["set-action! to an action that does not exist"
          #(action/set-action! (button/new) app :nope) #(re-find #"no action :nope" (:message %))]
         ["set-action! without the value a parameter needs"
          #(action/set-action! (button/new) app :zoom) #(re-find #"type i; give a value" (:message %))]
         ["set-action! with a value for an action that takes none"
          #(action/set-action! (button/new) app :quit 1) #(re-find #"takes no parameter" (:message %))]
         ["set-action! with a value that does not fit"
          #(action/set-action! (button/new) app :zoom "big") #(= :tapi/bad-action (:type %))]
         ["set-action! on a widget that is not actionable"
          #(action/set-action! (box/new :vertical 0) app :quit) #(= :tapi/bad-action (:type %))]
         ["a widget's action without its prefix"
          #(action/qualify (box/new :vertical 0) :x) #(= :tapi/bad-action (:type %))]
         ["a group's action without a prefix"
          #(action/qualify (action/install! (simple-action-group/new) {:x identity}) :x)
          #(re-find #"named by it, its prefix and the name" (:message %))]
         ["a group's action that is not there"
          #(action/qualify (action/install! (simple-action-group/new) {:x identity}) :doc :y)
          #(re-find #"has no action :y" (:message %))]
         ["accels on a group, which has no application"
          #(action/install! (simple-action-group/new) {:x {:accels ["<Control>x"] :on-activate identity}})
          #(re-find #":accels need" (:message %))]
         ["a prefix the widget has no actions under"
          #(action/qualify (box/new :vertical 0) :p :x) #(re-find #"no actions installed" (:message %))]]]
  (let [e (thrown f)]
    (check (str "refused: " label) (and e (pred e)) e)))
(check "a refused install! adds nothing, even the entries that were fine"
       (do (thrown #(action/install! app {:fine identity :bad {:on-activat identity}}))
           (not (action-group/has-action? app "fine"))))

(let [n (count @results) bad (count (remove true? @results))]
  (println (format "\n%d checks, %d failed" n bad))
  (System/exit (if (zero? bad) 0 1)))
