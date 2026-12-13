(ns tapi.ownership-test
  "Ownership against real GObject refcounts. Uses GObject and GInitiallyUnowned
  directly, so no display is needed.

  Vocabulary: the *owner* is a reference held by something other than Clojure,
  standing in for a C container. While an owner exists, the canonical handle is
  held strongly (so its signal handlers keep working); once the owner lets go,
  the handle is garbage unless the program still uses it."
  (:require [clojure.test :refer [deftest is testing use-fixtures]]
            [jolt.ffi :as ffi]
            [tapi.object :as obj]
            [tapi.ownership :as own]))

(ffi/defcfn g-object-type "g_object_get_type" [] :size_t)
(ffi/defcfn g-unowned-type "g_initially_unowned_get_type" [] :size_t)
(ffi/defcfn g-object-new "g_object_new" [:size_t :pointer] :pointer)
(ffi/defcfn g-ref "g_object_ref" [:pointer] :pointer)
(ffi/defcfn g-ref-sink "g_object_ref_sink" [:pointer] :pointer)
(ffi/defcfn g-unref "g_object_unref" [:pointer] :void)
(ffi/defcfn g-floating? "g_object_is_floating" [:pointer] :int)
(ffi/defcfn g-weak "g_object_add_weak_pointer" [:pointer :pointer] :void)
(ffi/defcfn g-ctx-default "g_main_context_default" [] :pointer)
(ffi/defcfn g-ctx-acquire "g_main_context_acquire" [:pointer] :int)
(ffi/defcfn g-ctx-release "g_main_context_release" [:pointer] :void)
(ffi/defcfn g-ctx-iterate "g_main_context_iteration" [:pointer :int] :int)

(defn- rc [p] (ffi/read p :uint32 8))

;; No main loop runs here, so this thread is GTK's by declaration: releases
;; and flush! run on it (see tapi.ownership/main-thread?).
(own/claim-main-thread!)

(defn- fresh
  "A new object plus a weak-pointer slot that reads NULL once it is finalized."
  [type]
  (let [p (g-object-new type 0)
        slot (ffi/alloc :pointer)]
    (ffi/write slot :pointer p)
    (g-weak p slot)
    {:p p :slot slot}))

(defn- alive? [{:keys [slot]}] (not (ffi/null? (ffi/read slot :pointer))))

;; These run in their own frame so the handle is unreachable afterwards.
(defn- acquire-and-drop [p] (own/acquire p) nil)
(defn- adopt-and-drop [p] (own/adopt p) nil)
(defn- sink-and-drop [p] (own/sink p) nil)

(defn- clean-state! []
  (own/set-dispatcher! own/default-dispatch!)
  (own/collect!)
  (own/collect!))

(use-fixtures :each (fn [t] (clean-state!) (t) (clean-state!)))

(deftest acquire-with-an-owner
  (let [{:keys [p] :as o} (fresh (g-object-type))]   ; the test is the owner
    (is (= 1 (rc p)))
    (let [h (own/acquire p)]
      (is (= 2 (rc p)) "the handle's toggle reference, next to the owner's")
      (is (obj/object? h))
      (is (= p (obj/ptr h))))
    (acquire-and-drop p)
    (own/collect!)
    (is (= 2 (rc p)) "an owned object keeps its handle strongly held, so handlers keep working")
    (g-unref p)                                       ; the owner lets go: the toggle is the last reference
    (is (= 1 (rc p)))
    (is (alive? o))
    (own/collect!)
    (is (not (alive? o)) "now the handle is garbage, and releasing it frees the object")))

(deftest adopt-sole-owner
  (let [{:keys [p] :as o} (fresh (g-object-type))]
    (adopt-and-drop p)                 ; we hold the only reference
    (is (= 1 (rc p)) "adopt turns our reference into the toggle reference; none is added")
    (own/collect!)
    (is (not (alive? o)) "dropping the handle frees the object")))

(deftest floating-objects
  (testing "acquire leaves a floating reference to its owner: a borrowed object is not ours"
    (let [{:keys [p] :as o} (fresh (g-unowned-type))]
      (is (= 1 (g-floating? p)))
      (let [h (own/acquire p)]
        (is (= 2 (rc p)) "a plain reference of our own beside the floating one")
        (is (= 1 (g-floating? p)))
        (own/collect!)
        (is (alive? o) "the floating reference is C's: the handle is held")
        (is (some? h)))
      (own/collect!)
      (is (alive? o) "and the object stays its owner's")
      (is (= 2 (rc p)) "the handle stays rooted while C holds the object")
      (is (= 1 (g-floating? p)))
      (g-unref p)                        ; the owner lets go
      (own/collect!)
      (is (not (alive? o)))))
  (testing "sink takes a floating reference over, as a constructor's caller does"
    (let [{:keys [p] :as o} (fresh (g-unowned-type))]
      (let [h (own/sink p)]
        (is (= 1 (rc p)))
        (is (= 0 (g-floating? p)))
        (is (some? h)))
      (own/collect!)
      (is (not (alive? o)))))
  (testing "a handle made while the object was floating leaves sink its reference"
    (let [{:keys [p] :as o} (fresh (g-unowned-type))]
      (acquire-and-drop p)               ; C called into Clojure while making it
      (sink-and-drop p)
      (is (= 1 (rc p)))
      (is (= 0 (g-floating? p)))
      (own/collect!)
      (is (not (alive? o)))))
  (testing "sink of an object that is not floating borrows it"
    (let [{:keys [p] :as o} (fresh (g-object-type))]
      (sink-and-drop p)
      (own/collect!)
      (is (alive? o) "the caller's reference is untouched")
      (g-unref p)
      (own/collect!)
      (is (not (alive? o)))))
  (testing "adopt of a floating object behaves the same"
    (let [{:keys [p] :as o} (fresh (g-unowned-type))]
      (adopt-and-drop p)
      (own/collect!)
      (is (not (alive? o)))))
  (testing "adopt sinks, so a container that adopts the object later takes its own reference"
    (let [{:keys [p] :as o} (fresh (g-unowned-type))
          h (own/adopt p)]
      (is (= 0 (g-floating? p)) "no longer floating")
      (g-ref-sink p)                    ; what gtk_widget_set_parent does
      (is (= 2 (rc p)) "the parent's reference is separate from ours")
      (g-unref p)                       ; the parent lets go
      (is (alive? o))
      (is (some? h)))))

(deftest retained-handles-survive
  (let [{:keys [p] :as o} (fresh (g-object-type))
        h (own/adopt p)]
    (own/collect!)
    (own/collect!)
    (is (alive? o))
    (is (= 1 (rc p)))
    (is (= p (obj/ptr h)) "keeps h reachable")))

(deftest one-canonical-handle-per-object
  (let [{:keys [p]} (fresh (g-object-type))
        a (own/acquire p)
        b (own/acquire p)]
    (is (identical? a b))
    (is (= 2 (rc p)) "one toggle reference however many times it is acquired")
    (is (= a b))
    (is (= (hash a) (hash b)))
    (testing "adopt of an object that already has a handle gives the reference back"
      (g-ref p)                         ; C hands us a transfer=full reference
      (is (= 3 (rc p)))
      (is (identical? a (own/adopt p)))
      (is (= 2 (rc p))))
    (g-unref p)))

(deftest ptr-accepts-handles-pointers-and-nil
  (is (nil? (obj/ptr nil)))
  (is (= 42 (obj/ptr 42)))
  (is (thrown? Exception (obj/ptr "nope")))
  (is (nil? (own/acquire 0)))
  (is (nil? (own/adopt 0))))

(deftest ref-for-transfer-full-arguments
  (let [{:keys [p] :as o} (fresh (g-object-type))
        h (own/adopt p)]
    (is (= 1 (rc p)))
    (let [given (own/ref! h)]
      (is (= p given))
      (is (= 2 (rc p)) "C will consume this extra reference")
      (g-unref given))                 ; stands in for C consuming it
    (is (= 1 (rc p)))
    (is (alive? o))
    (is (some? h))))

(deftest many-cycles
  (testing "objects only we own"
    (let [objs (vec (repeatedly 500 #(fresh (g-unowned-type))))]
      (doseq [o objs] (sink-and-drop (:p o)))
      (own/collect!)
      (is (every? (complement alive?) objs) "no object leaked")
      (is (zero? (own/pending-count)))))
  (testing "objects with an owner stay until the owner lets go"
    (let [objs (vec (repeatedly 200 #(fresh (g-object-type))))]
      (doseq [o objs] (acquire-and-drop (:p o)))
      (own/collect!)
      (is (every? alive? objs))
      (is (every? #(= 2 (rc (:p %))) objs))
      (doseq [o objs] (g-unref (:p o)))
      (own/collect!)
      (is (every? (complement alive?) objs)))))

(deftest custom-dispatcher
  (let [released (atom [])
        {:keys [p] :as o} (fresh (g-object-type))]
    (own/set-dispatcher! (fn [release] (swap! released conj release)))
    (adopt-and-drop p)
    (own/collect!)
    (is (= 1 (count @released)) "the dispatcher received the release")
    (is (alive? o) "and nothing was released behind its back")
    ((first @released))
    (is (not (alive? o)) "running the release frees the object")
    ((first @released))                 ; releasing twice is harmless
    (is (not (alive? o)))))

(deftest stale-toggle-is-handed-over
  ;; A handle was collected, but its release has not run yet. GObject allows
  ;; one toggle reference per object, so a new handle must take over cleanly.
  (let [released (atom [])
        {:keys [p] :as o} (fresh (g-object-type))]     ; the test owns one reference
    (own/set-dispatcher! (fn [release] (swap! released conj release)))
    (acquire-and-drop p)
    (g-unref p)                                         ; owner lets go: only the toggle remains
    (own/collect!)
    (is (= 1 (count @released)) "the old handle's release is pending")
    (is (= 1 (rc p)))
    (g-ref p)                                           ; a new owner appears before the release runs
    (let [h (own/acquire p)]
      (is (alive? o))
      (is (= 2 (rc p)) "the stale toggle was released: owner + the new handle's toggle")
      ((first @released))                               ; the old release finally runs: a no-op
      (is (= 2 (rc p)) "and does not touch the new handle's toggle reference")
      (is (identical? h (own/acquire p))))
    (own/set-dispatcher! own/default-dispatch!)
    (g-unref p)
    (own/collect!)
    (is (not (alive? o)))))

(deftest pinned-handles-are-never-collected
  (let [{:keys [p] :as o} (fresh (g-unowned-type))]
    ((fn [] (own/pin! (own/acquire p)) nil))
    (own/collect!)
    (is (alive? o))))

(defn- error-type
  "Calls f on a new thread; answers the :type of what it threw, or :none."
  [f]
  @(future (try (f) :none (catch Exception e (:type (ex-data e))))))

(deftest gtk-thread
  (testing "the claimed thread is the main thread; another thread is not"
    (is (true? (own/main-thread?)))
    (is (false? @(future (own/main-thread?)))))
  (testing "another thread cannot claim it; this one can again"
    (is (= :tapi/wrong-thread (error-type own/claim-main-thread!)))
    (is (true? (own/claim-main-thread!))))
  (testing "a thread that acquires the main context is still not the main thread"
    (let [ctx (g-ctx-default)]
      (is (= [1 false] @(future (let [ok (g-ctx-acquire ctx)]
                                  (try [ok (own/main-thread?)]
                                       (finally (g-ctx-release ctx)))))))))
  (testing "flush! and shutdown! refuse another thread while releases are pending"
    (let [{:keys [p] :as o} (fresh (g-object-type))]
      (adopt-and-drop p)
      ((resolve 'jolt.host/gc-full!))
      @(future (ffi/drain-auto-arenas!))   ; queued: not GTK's thread
      (is (= 1 (own/pending-count)))
      (is (= :tapi/wrong-thread (error-type own/flush!)))
      (is (= :tapi/wrong-thread (error-type own/shutdown!)))
      (is (= :tapi/wrong-thread (error-type own/collect!)))
      (is (= 1 (own/pending-count)) "the queue is left as it was")
      (is (alive? o) "and nothing was released off GTK's thread")
      (is (= 1 (own/flush!)) "GTK's thread runs it")
      (is (not (alive? o)))))
  (testing "with nothing pending, flush! is harmless anywhere"
    (is (= 0 @(future (own/flush!)))))
  (testing "collect! counts a release Jolt drained before it, as callers loop on its answer"
    (let [{:keys [p] :as o} (fresh (g-object-type))]
      (adopt-and-drop p)
      ((resolve 'jolt.host/gc-full!))
      (ffi/drain-auto-arenas!)             ; as any FFI allocation may: queued
      (is (= 1 (own/pending-count)))
      (is (= 1 (own/collect!)))
      (is (not (alive? o))))))

(deftest threads
  (let [ctx (g-ctx-default)]
    (is (= 1 (g-ctx-acquire ctx)) "this thread now owns the main context")
    (try
      (testing "cleanup on the main thread is queued too: the drain may run inside a call C made"
        (let [{:keys [p] :as o} (fresh (g-object-type))]
          (adopt-and-drop p)
          ((resolve 'jolt.host/gc-full!))
          (is (= 1 (ffi/drain-auto-arenas!)))
          (is (alive? o) "not released where the drain ran")
          (is (= 1 (own/pending-count)))
          (g-ctx-iterate ctx 0)         ; the main loop runs the idle source
          (is (zero? (own/pending-count)))
          (is (not (alive? o)))))
      (testing "cleanup on another thread is queued, then the main loop releases it"
        (let [{:keys [p] :as o} (fresh (g-object-type))]
          (adopt-and-drop p)
          ((resolve 'jolt.host/gc-full!))
          (is (= 1 @(future (ffi/drain-auto-arenas!))))
          (is (alive? o) "not released off the main thread")
          (is (= 1 (own/pending-count)))
          (g-ctx-iterate ctx 0)         ; run the g_idle_add callback
          (is (zero? (own/pending-count)))
          (is (not (alive? o)))))
      (testing "shutdown! flushes a pending queue"
        (let [{:keys [p] :as o} (fresh (g-object-type))]
          (adopt-and-drop p)
          ((resolve 'jolt.host/gc-full!))
          @(future (ffi/drain-auto-arenas!))
          (is (= 1 (own/pending-count)))
          (is (= 1 (own/shutdown!)))
          (is (zero? (own/pending-count)))
          (g-ctx-iterate ctx 0)         ; clear the stale idle source
          (is (not (alive? o)))))
      (finally (g-ctx-release ctx)))))
