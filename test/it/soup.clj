(ns it.soup
  "libsoup against a server of our own: a GSocketService on localhost that
  answers each request with a fixed response, so no network is needed.
  Soup's calls are asynchronous on the main loop, as an application makes
  them. Needs no display:

      jolt -A:dev run -m it.soup"
  (:require [clojure.string :as str]
            [jolt.ffi :as ffi]
            [tapi.ownership :as own]
            [glib.bytes :as bytes]
            [gio.input-stream :as input-stream]
            [gio.io-stream :as io-stream]
            [gio.output-stream :as output-stream]
            [gio.socket-listener :as socket-listener]
            [gio.socket-service :as socket-service]
            [soup.message :as message]
            [soup.message-headers :as message-headers]
            [soup.session :as session]))

(ffi/defcfn main-iteration "g_main_context_iteration" [:pointer :int] :int)

(defn spin-until
  "Runs the default main context without blocking until (pred) or ~5 s pass."
  [pred]
  (loop [n 0]
    (cond (pred) true
          (> n 500) false
          :else (do (while (pos? (main-iteration 0 0)))
                    (Thread/sleep 10)
                    (recur (inc n))))))

(def results (atom []))
(defn check [label ok? & [detail]]
  (swap! results conj (boolean ok?))
  (println (if ok? "PASS" "FAIL") label (if (and (not ok?) detail) (pr-str detail) "")))

(own/claim-main-thread!)

;; ---------------------------------------------------------------------------
;; The server: reads the request, answers (response path) for its path

(def requests (atom []))

(defn- response [path]
  (case path
    "/feed.xml" (str "HTTP/1.1 200 OK\r\nContent-Type: application/atom+xml\r\n"
                     "X-Test: yes\r\nContent-Length: 13\r\nConnection: close\r\n\r\n<feed></feed>")
    (str "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")))

(defn- on-incoming [_service connection _source]
  (input-stream/read-bytes-async! (io-stream/input-stream connection) 4096
    (fn [in result]
      (let [request (String. ^bytes (bytes/data (input-stream/read-bytes-finish in result)) "UTF-8")
            path    (second (re-find #"^GET (\S+)" request))]
        (swap! requests conj request)
        (output-stream/write-all (io-stream/output-stream connection) (response path))
        (io-stream/close connection))))
  true)

(def service (socket-service/new))
(def port (socket-listener/add-any-inet-port service nil))
(socket-service/connect-incoming! service on-incoming)
(socket-service/start! service)

(defn- url [path] (str "http://127.0.0.1:" port path))

;; ---------------------------------------------------------------------------

(def s (doto (session/new) (session/set-user-agent! "Tapi test")))

(defn- fetch
  "[message, bytes or the exception] of an asynchronous GET."
  [path]
  (let [msg  (message/new "GET" (url path))
        done (promise)]
    (session/send-and-read-async! s msg
      (fn [_ result]
        (deliver done (try (session/send-and-read-finish s result)
                           (catch Exception e e)))))
    (spin-until #(realized? done))
    [msg (deref done 0 ::timed-out)]))

(let [[msg body] (fetch "/feed.xml")]
  (check "send-and-read-async! calls back, and finish answers GBytes"
         (and (not (instance? Exception body)) (= "<feed></feed>" (String. ^bytes (bytes/data body) "UTF-8")))
         body)
  (check "the status is an enum keyword" (= :ok (message/status msg)) (message/status msg))
  (check "the reason phrase" (= "OK" (message/reason-phrase msg)))
  (check "response headers by name"
         (= "yes" (message-headers/get-one (message/response-headers msg) "X-Test")))
  (check "the user agent was sent"
         (some #(str/includes? % "User-Agent: Tapi test") @requests) @requests))

(let [[msg body] (fetch "/missing")]
  (check "an HTTP error is a status, not an exception"
         (and (not (instance? Exception body)) (= :not-found (message/status msg)))
         [(message/status msg) body]))

(let [_    (socket-service/stop! service)
      _    (socket-listener/close! service)
      [_ e] (fetch "/feed.xml")]
  (check "a refused connection is an exception from finish, keyed by its GError"
         (and (instance? Exception e) (= :g-io-error/connection-refused (:error (ex-data e))))
         (when (instance? Exception e) (ex-data e))))

(check "an address soup cannot use: message/new answers nil" (nil? (message/new "GET" "not a url")))

(let [failed (count (remove true? @results))]
  (println (format "\n%d checks, %d failed" (count @results) failed))
  (System/exit (if (zero? failed) 0 1)))
