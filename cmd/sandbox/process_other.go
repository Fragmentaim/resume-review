//go:build !linux

package main

import "net/http"

func watchSessions(mux *http.ServeMux, proxy http.Handler) {
	mux.HandleFunc("POST /session/{role}", func(w http.ResponseWriter, r *http.Request) {
		r.URL.Path = "/runtime/" + r.PathValue("role")
		proxy.ServeHTTP(w, r)
	})
}
