(ns tapi.array-test
  "Arrays of bytes and numbers, through generated functions and real GLib
  and Gio."
  (:require [clojure.test :refer [deftest is testing]]
            [jolt.ffi :as ffi]
            [gio.file :as file]
            [gio.input-stream :as input]
            [gio.memory-input-stream :as memory-input]
            [gio.output-stream :as output]
            [glib.bytes :as bytes]
            [glib.functions.checksum :as checksum]
            [glib.functions.shell :as shell]
            [glib.key-file :as key-file]
            [gobject.functions.type :as type]
            [gobject.initially-unowned :as unowned]
            [gobject.object :as gobject]))

(ffi/defcfn iterate! "g_main_context_iteration" [:pointer :int] :int)

(defn- wait! [pred]
  (loop [n 0]
    (cond (pred) true
          (> n 2000) false
          :else (do (iterate! 0 0) (Thread/sleep 1) (recur (inc n))))))

(defn- err [f] (try (f) nil (catch Exception e e)))

(def every-byte (byte-array (map unchecked-byte (range 256))))
(def big (byte-array (map #(unchecked-byte (* 31 %)) (range 300000))))

(defn- temp [n] (file/new-for-path (str (System/getProperty "java.io.tmpdir") "/tapi-array-test-" n)))

(deftest bytes-both-ways
  (testing "every byte, zero included, comes back as it went"
    (is (= (seq every-byte) (seq (bytes/data (bytes/new every-byte)))))
    (is (bytes? (bytes/data (bytes/new every-byte)))))
  (testing "a string goes in as UTF-8, its length in bytes"
    (is (= 6 (bytes/size (bytes/new "héllo"))))
    (is (= "héllo" (String. (bytes/data (bytes/new "héllo")) "UTF-8"))))
  (testing "no bytes are an empty array, not nil"
    (is (= [0 0] [(count (bytes/data (bytes/new ""))) (count (bytes/data (bytes/new nil)))])))
  (testing "a function that consumes its instance gets a reference of its own"
    (let [b (bytes/new "kept")]
      (dotimes [_ 20] (is (= 4 (count (bytes/unref-to-data b)))))
      (is (= "kept" (String. (bytes/data b) "UTF-8")))))
  (testing "anything else is refused before C"
    (is (= "glib.functions.checksum/compute-checksum-for-data: data must be a byte-array or a string, got a collection, [1 2]"
           (ex-message (err #(checksum/compute-checksum-for-data :md5 [1 2])))))
    (is (= "900150983cd24fb0d6963f7d28e17f72" (checksum/compute-checksum-for-data :md5 "abc")))))

(deftest files
  (let [f (temp "sync")]
    (try
      (testing "save and load"
        (let [[ok? etag] (file/replace-contents f big nil false #{})]
          (is (true? ok?))
          (is (string? etag)))
        (let [[ok? contents etag] (file/load-contents f)]
          (is (true? ok?))
          (is (= (seq big) (seq contents)))
          (is (string? etag))))
      (testing "an empty file"
        (file/replace-contents f "" nil false #{})
        (is (= 0 (count (second (file/load-contents f))))))
      (testing "an error is thrown as ever, the array not read"
        (is (= :tapi/gerror (:type (ex-data (err #(file/load-contents (temp "missing"))))))))
      (finally (file/delete f)))))

(deftest asynchronous-writes
  (testing "the bytes stay valid until the callback, whatever is allocated meanwhile"
    (let [f (temp "async") done (atom nil)]
      (try
        (file/replace-contents-async! f big nil false #{}
                                      (fn [source result]
                                        (reset! done (file/replace-contents-finish source result))))
        (dotimes [_ 50] (bytes/new (byte-array 300000)))
        (System/gc)
        (is (wait! #(some? @done)))
        (is (true? (first @done)))
        (is (= (seq big) (seq (second (file/load-contents f)))))
        (testing "also without a callback"
          (file/replace-contents-async! f "no callback" nil false #{} nil)
          (is (wait! #(= "no callback" (String. (second (file/load-contents f)) "UTF-8")))))
        (finally (file/delete f))))))

(deftest streams
  (let [f (temp "stream") out (file/replace f nil false #{})]
    (try
      (is (= [true 5] (output/write-all out "first")))
      (is (= 7 (output/write out (.getBytes " second" "UTF-8"))))
      (output/close out)
      (let [in (file/read f)]
        (is (= "first sec" (String. (bytes/data (input/read-bytes in 9)) "UTF-8"))))
      (finally (file/delete f))))
  (is (= "ab" (String. (bytes/data (input/read-bytes (memory-input/new-from-bytes (bytes/new "abc")) 2)) "UTF-8"))))

(deftest numbers-booleans-strings
  (let [k (key-file/new)]
    (key-file/set-integer-list! k "g" "ints" [1 -2 3])
    (key-file/set-double-list! k "g" "doubles" [1 2.5])
    (key-file/set-boolean-list! k "g" "flags" [true false nil])
    (is (= [1 -2 3] (key-file/get-integer-list k "g" "ints")))
    (is (= [1.0 2.5] (key-file/get-double-list k "g" "doubles")))
    (is (= [true false false] (key-file/get-boolean-list k "g" "flags")))
    (is (re-find #"must be a collection of integers from -2147483648 to 2147483647, got"
                 (ex-message (err #(key-file/set-integer-list! k "g" "ints" [1 "2"])))))
    (is (re-find #"must be a collection of numbers"
                 (ex-message (err #(key-file/set-double-list! k "g" "doubles" 5))))))
  (testing "GTypes returned with a length, and an array in an out-parameter"
    (is (some #{(unowned/gtype)} (type/type-children (gobject/gtype))))
    (is (= [true ["ls" "a b"]] (shell/shell-parse-argv "ls 'a b'")))))
