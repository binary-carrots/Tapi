(ns tapi.error-test
  "GErrors thrown as exceptions, with their names (<lib>.errors)."
  (:require [clojure.test :refer [deftest is testing]]
            [jolt.ffi :as ffi]
            [tapi.core :as tapi]
            [tapi.variant :as variant]
            [gio.file :as file]
            [glib.key-file :as key-file]))

(ffi/defcfn ^:private set-error "g_set_error_literal" [:pointer :uint32 :int :string] :void)
(ffi/defcfn ^:private quark "g_quark_from_string" [:string] :uint32)

(defn- data-of [f] (try (f) nil (catch Exception e (ex-data e))))

(defn- thrown [domain code]
  (data-of #(let [slot (ffi/alloc :pointer)]
              (try (set-error slot (quark domain) code "no")
                   (tapi/check-error! slot)
                   (finally (ffi/free slot))))))

(deftest names
  (testing "a GLib, a Gio and a variant error, from the functions that raise them"
    (is (= {:type :tapi/gerror :error :g-key-file-error/group-not-found
            :domain "g-key-file-error-quark" :code 4}
           (data-of #(key-file/get-string (key-file/new) "g" "k"))))
    (is (= :g-io-error/not-found
           (:error (data-of #(file/load-contents (file/new-for-path "/nonexistent/x"))))))
    (is (= "g-variant-parse-error" (namespace (:error (data-of #(variant/parse "[1,")))))))
  (testing "names follow the C constant, not the domain: G_SPAWN_ERROR_FORK"
    (is (= :g-spawn-error/fork (:error (thrown "g-exec-error-quark" 0)))))
  (testing "a code with two names has the first"
    (is (= :g-io-error/broken-pipe (:error (thrown "g-io-error-quark" 44)))))
  (testing "no name: the domain and the code are there"
    (is (= {:type :tapi/gerror :domain "g-io-error-quark" :code 9999} (thrown "g-io-error-quark" 9999)))
    (is (= {:type :tapi/gerror :domain "my-error" :code 3} (thrown "my-error" 3)))))
