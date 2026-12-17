(ns clj-git.impl.redact-test
  (:require [clj-git.impl.redact :as redact]
            [clojure.test :refer [are deftest is]]))

(deftest text
  (are [in out] (= out (redact/text in))
    "https://user:pw@h/x" "https://REDACTED@h/x"
    "https://token@h/x" "https://REDACTED@h/x"
    "https://user:p@ss@h/x" "https://REDACTED@h/x"
    "ssh://git@h/x" "ssh://git@h/x"
    "ssh://git:p@ss@h/x" "ssh://git:REDACTED@h/x"
    "ftp://:pw@h/x" "ftp://:REDACTED@h/x"
    "git@h:a/b" "git@h:a/b"
    "https://h/a@b https://u:p@h" "https://h/a@b https://REDACTED@h"
    "" ""))

(deftest config-entry
  (are [key value expected] (= expected
                               (select-keys (redact/config-entry {:key key :value value})
                                            [:value :redacted?]))
    "user.name" "Ada" {:value "Ada"}
    "github.token" "abc" {:value "REDACTED" :redacted? true}
    "sendemail.smtppass" "abc" {:value "REDACTED" :redacted? true}
    "sendemail.x.smtpPassword" "abc" {:value "REDACTED" :redacted? true}
    "http.https://h/.extraheader" "Authorization: basic abc" {:value "REDACTED" :redacted? true}
    "http.proxy" "http://u:p@h" {:value "http://REDACTED@h" :redacted? true}
    "credential.helper" "!echo password=x" {:value "REDACTED" :redacted? true}
    "credential.helper" "osxkeychain" {:value "osxkeychain"}
    "http.sslcertpasswordprotected" "true" {:value "true"}
    "token.user.name" "Ada" {:value "Ada"}
    "x.token" nil {:value nil}
    "x.token" "" {:value ""})
  (is (= {:key "url.https://REDACTED@h/.insteadof" :value "h:" :redacted? true}
         (redact/config-entry {:key "url.https://u:p@h/.insteadof" :value "h:"}))))
