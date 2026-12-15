(ns tapi.callback-test
  "Callback handlers with arrays, out arguments, and results C keeps or
  takes, called as C would call them: with C memory made here. The callback
  types are made up; the C functions that take such callbacks are checked
  against real GLib and GTK in it.gtk-callbacks."
  (:require [clojure.test :refer [deftest is testing]]
            [jolt.ffi :as ffi]
            [tapi.boxed :as boxed]
            [tapi.callback :as callback]
            [tapi.value :as value]
            [gobject.value :as gvalue]
            [glib.functions.messages]))

(def ^:private handler-fn @#'callback/handler-fn)

(def ^:private ud {:ffi :pointer :marshal :user-data})
(def ^:private int-out {:ffi :pointer :marshal :out :inner {:ffi :int :marshal :none}})
(def ^:private g-type-int 24)
(def ^:private value-size 24)

(defn- with-errors
  "Calls (f), collecting what reaches tapi.callback/on-error; answers
  [f's value, the errors' messages]."
  [f]
  (let [seen (atom [])
        old  @callback/on-error]
    (reset! callback/on-error (fn [_ e] (swap! seen conj (ex-message e))))
    (try [(f) @seen]
         (finally (reset! callback/on-error old)))))

(deftest out-arguments
  (let [d {:type "Test.Size" :args [{:ffi :int :marshal :none} int-out int-out ud]
           :ret {:ffi :int :marshal :boolean}}
        w (ffi/alloc :int)
        h (ffi/alloc :int)]
    (try
      (testing "f answers C's result, then one value per out argument"
        (let [call (handler-fn d (fn [size] [true (* 2 size) (* 3 size)]) nil)]
          (is (= 1 (call 7 w h)))
          (is (= [14 21] [(ffi/read w :int) (ffi/read h :int)]))))
      (testing "an out argument C passes as NULL is not written"
        (is (= 1 ((handler-fn d (fn [_] [true 5 6]) nil) 1 w 0)))
        (is (= 5 (ffi/read w :int))))
      (testing "when f throws, C gets zeros, and the error goes to on-error"
        (let [[r errs] (with-errors #((handler-fn d (fn [_] (throw (ex-info "boom" {}))) nil) 1 w h))]
          (is (= 0 r))
          (is (= [0 0] [(ffi/read w :int) (ffi/read h :int)]))
          (is (= ["boom"] errs))))
      (testing "a result of the wrong shape is an error, not a write"
        (ffi/write w :int 9)
        (let [[r errs] (with-errors #((handler-fn d (fn [_] [true 1]) nil) 1 w h))]
          (is (= 0 r))
          (is (= 0 (ffi/read w :int)) "zeroed")
          (is (re-find #"vector of 3 values" (first errs)))))
      (testing "a void callback answers its out arguments alone"
        (let [d {:type "Test.Void" :args [int-out ud] :ret {:ffi :void :marshal :none}}]
          (is (nil? ((handler-fn d (fn [] 11) nil) w)))
          (is (= 11 (ffi/read w :int)))))
      (finally (ffi/free w) (ffi/free h)))))

(deftest gvalue-out-argument
  (testing "a GValue C allocated and initialised takes f's value by its type"
    (let [d {:type "Test.Modify"
             :args [{:ffi :pointer :marshal :out :inner {:ffi :pointer :marshal :value}}
                    {:ffi :int :marshal :none} ud]
             :ret {:ffi :void :marshal :none}}]
      (value/with-value g-type-int
        (fn [v]
          ((handler-fn d (fn [column] (* 10 column)) nil) v 4)
          (is (= 40 (value/read v))))))))

(deftest arrays
  (testing "GValues C lends, as Clojure values; the length is hidden from f"
    (let [p (ffi/alloc (* 3 value-size))]
      (try
        (doseq [i (range 3)]
          (gvalue/init (+ p (* i value-size)) g-type-int)
          (gvalue/set-int! (+ p (* i value-size)) (* i 100)))
        (let [seen (atom nil)
              d    {:type "Test.Hook"
                    :args [{:ffi :pointer :marshal :array :elem {:ffi :pointer :marshal :value} :length 1}
                           {:ffi :uint :marshal :hidden} ud]
                    :ret {:ffi :int :marshal :boolean}}]
          (is (= 1 ((handler-fn d (fn [vs] (reset! seen vs) true) nil) p 3)))
          (is (= [0 100 200] @seen)))
        (testing "with user_data first, the length's position still holds"
          (let [seen (atom nil)
                d    {:type "Test.Hook2"
                      :args [ud {:ffi :pointer :marshal :array :elem {:ffi :pointer :marshal :value} :length 2}
                             {:ffi :uint :marshal :hidden}]
                      :ret {:ffi :void :marshal :none}}]
            ((handler-fn d (fn [vs] (reset! seen vs)) nil) p 2)
            (is (= [0 100] @seen))))
        (finally (ffi/free p)))))
  (testing "structs stored in the array: each copied into a handle of its own"
    (let [rec  @#'glib.functions.messages/rec-g-lib-log-field
          size (:size rec)
          p    (ffi/alloc (* 2 size))
          k1   (ffi/string->ptr "MESSAGE")
          k2   (ffi/string->ptr "PRIORITY")
          seen (atom nil)
          d    {:type "Test.Writer"
                :args [{:ffi :uint :marshal :none}
                       {:ffi :pointer :marshal :array :elem {:ffi :pointer :marshal :record :rec rec} :length 2}
                       {:ffi :size_t :marshal :hidden} ud]
                :ret {:ffi :int :marshal :none}}]
      (try
        (ffi/write p :pointer k1 0)
        (ffi/write p :long -1 16)
        (ffi/write p :pointer k2 size)
        (ffi/write p :long 4 (+ size 16))
        (is (= 1 ((handler-fn d (fn [_ fields] (reset! seen fields) 1) nil) 0 p 2)))
        (is (every? boxed/boxed? @seen))
        (is (= [["MESSAGE" -1] ["PRIORITY" 4]]
               (mapv (juxt :key :length) (map boxed/fields @seen))))
        (is (not= p (boxed/ptr (first @seen))) "a copy, not C's memory")
        (finally (ffi/free p) (ffi/free k1) (ffi/free k2)))))
  (testing "a NULL array is empty"
    (let [d {:type "Test.Strings"
             :args [{:ffi :pointer :marshal :array :elem {:ffi :pointer :marshal :string}} ud]
             :ret {:ffi :void :marshal :none}}
          seen (atom :unset)]
      ((handler-fn d #(reset! seen %) nil) 0)
      (is (= [] @seen))))
  (testing "pointers ending in NULL"
    (let [a (ffi/string->ptr "a")
          b (ffi/string->ptr "b")
          p (ffi/alloc 24)
          d {:type "Test.Strings"
             :args [{:ffi :pointer :marshal :array :elem {:ffi :pointer :marshal :string}} ud]
             :ret {:ffi :void :marshal :none}}
          seen (atom nil)]
      (try
        (ffi/write p :pointer a 0)
        (ffi/write p :pointer b 8)
        ((handler-fn d #(reset! seen %) nil) p)
        (is (= ["a" "b"] @seen))
        (finally (ffi/free p) (ffi/free a) (ffi/free b))))))

(deftest results-c-keeps
  (testing "a string C neither frees nor copies is interned: the same copy for equal strings"
    (let [d    {:type "Test.Translate" :args [{:ffi :string :marshal :string} ud]
                :ret {:ffi :pointer :marshal :string}}
          call (handler-fn d #(str "<" % ">") nil)
          p1   (call "File")
          p2   (call "File")]
      (is (= "<File>" (ffi/ptr->string p1)))
      (is (= p1 p2))
      (is (not= p1 (call "Edit")))
      (is (= 0 ((handler-fn d (constantly nil) nil) "x")) "nil is NULL")))
  (testing "a fundamental-type instance C takes gets a reference from the type's ref function"
    (let [refs (atom [])
          d    {:type "Test.Filter" :args [{:ffi :pointer :marshal :fundamental} ud]
                :ret {:ffi :pointer :marshal :fundamental :transfer :full
                      :ref (fn [p] (swap! refs conj p) p)}}]
      (is (= 4096 ((handler-fn d identity nil) 4096)))
      (is (= [4096] @refs))
      (is (= 0 ((handler-fn d (constantly nil) nil) 4096)) "nil is NULL, with no reference")
      (is (= [4096] @refs)))))
