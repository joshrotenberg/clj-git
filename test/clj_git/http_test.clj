(ns clj-git.http-test
  "Errors of the real git for a remote on HTTP. The server is on the loopback
  address and gives the same response to every request."
  (:require [clj-git.core :as git]
            [clj-git.test-repo :as repo :refer [with-temp-dir]]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]])
  (:import [java.net InetAddress ServerSocket]))

(def password "s3cr3t-pw")

(defn- respond [socket response]
  (with-open [socket socket]
    ;; Read the request first. If not, closing the socket can reset the connection.
    (let [reader (io/reader (.getInputStream socket))]
      (while (seq (.readLine reader))))
    (when response
      (doto (.getOutputStream socket)
        (.write (.getBytes ^String response))
        (.flush)))))

(defn- with-server
  "Call f with the port of a server that sends response, or closes the connection
  when response is nil."
  [response f]
  (with-open [server (ServerSocket. 0 50 (InetAddress/getByName "127.0.0.1"))]
    (doto (Thread. #(while (not (.isClosed server))
                      (try (respond (.accept server) response)
                           (catch java.io.IOException _))))
      (.setDaemon true)
      .start)
    (f (.getLocalPort server))))

(def page "<html>\n<body>Sign in</body>\n</html>\n")

(defn- response [status & headers]
  (str "HTTP/1.1 " status "\r\n"
       (str/join (map #(str % "\r\n") headers))
       "Content-Length: " (count page) "\r\nConnection: close\r\n\r\n" page))

(deftest errors-of-an-http-remote
  (with-temp-dir [dir]
    (repo/init! dir)
    (repo/commit-file! dir "a.txt" "a\n" "one")
    (let [head (repo/sh dir "rev-parse" "HEAD")
          clone (str dir "/clone")
          opts {:cwd dir :timeout-ms 20000
                :env (assoc repo/env "no_proxy" "127.0.0.1" "GIT_ASKPASS" "" "SSH_ASKPASS" "")}]
      (doseq [[text kind] {(response "401 Unauthorized" "WWW-Authenticate: Basic realm=\"x\"") :access-denied
                           (response "403 Forbidden") :access-denied
                           (response "404 Not Found") :remote-not-found
                           ;; A web page, and not a repository.
                           (response "200 OK" "Content-Type: text/html") :remote-not-found
                           (response "429 Too Many Requests") :remote-unavailable
                           (response "500 Internal Server Error") :remote-unavailable
                           (response "503 Service Unavailable") :remote-unavailable
                           nil :remote-unavailable}
              user ["" (str "ada:" password "@")]]
        (with-server text
          (fn [port]
            (let [url (str "http://" user "127.0.0.1:" port "/me/app.git")]
              (doseq [[op f] {:clone! #(git/clone! (assoc opts :url url :path clone))
                              :fetch! #(git/fetch! (assoc opts :remote url :refspecs ["main"]))
                              :pull! #(git/pull! (assoc opts :remote url :branch "main"))
                              :push! #(git/push! (assoc opts :remote url :refspecs ["main"]))}
                      :let [error (try (f) nil (catch Exception e e))]]
                (testing (str op " " (pr-str (some-> text str/split-lines first)) " " (pr-str user))
                  (is (= kind (:kind (git/error-data error))) (pr-str (git/error-data error)))
                  (is (not (str/includes? (pr-str (Throwable->map error)) password)))))))))
      (testing "nothing changed"
        (is (not (.exists (io/file clone))))
        (is (= head (repo/sh dir "rev-parse" "HEAD")))
        (is (= "refs/heads/main" (repo/sh dir "for-each-ref" "--format=%(refname)")))))))
