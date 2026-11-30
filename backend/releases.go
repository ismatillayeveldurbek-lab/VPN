package main

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"time"

	"github.com/shogo82148/androidbinary/apk"
)

// Release is the newest app build the admin published. The app checks it on start and
// offers an in-app update when its own versionCode is lower.
type Release struct {
	VersionCode int       `json:"versionCode"`
	VersionName string    `json:"versionName"`
	Notes       string    `json:"notes"`
	Required    bool      `json:"required"` // older versions must update before use
	Size        int64     `json:"size"`
	SHA256      string    `json:"sha256"`
	UploadedAt  time.Time `json:"uploadedAt"`
}

const (
	appPackage      = "uz.tulpor.vpn"
	maxReleaseBytes = 150 << 20
)

func (a *App) releaseDir() string  { return filepath.Join(a.cfg.DataDir, "release") }
func (a *App) releaseAPK() string  { return filepath.Join(a.releaseDir(), "tulpor.apk") }
func (a *App) releaseMeta() string { return filepath.Join(a.releaseDir(), "release.json") }

func (a *App) currentRelease() (*Release, error) {
	b, err := os.ReadFile(a.releaseMeta())
	if errors.Is(err, os.ErrNotExist) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	var r Release
	if err := json.Unmarshal(b, &r); err != nil {
		return nil, err
	}
	return &r, nil
}

func (a *App) saveReleaseMeta(r Release) error {
	b, _ := json.MarshalIndent(r, "", "  ")
	tmp := a.releaseMeta() + ".tmp"
	if err := os.WriteFile(tmp, b, 0o600); err != nil {
		return err
	}
	return os.Rename(tmp, a.releaseMeta())
}

func (a *App) releaseRoutes(mux *http.ServeMux) {
	mux.HandleFunc("GET /api/app/latest", func(w http.ResponseWriter, _ *http.Request) {
		r, err := a.currentRelease()
		if err != nil {
			internal(w, err)
			return
		}
		if r == nil {
			writeJSON(w, 200, map[string]any{"available": false})
			return
		}
		writeJSON(w, 200, map[string]any{"available": true, "release": r})
	})
	mux.HandleFunc("GET /api/app/download", a.serveAPK)
	mux.HandleFunc("GET /admin/api/release", a.admin(func(w http.ResponseWriter, _ *http.Request) {
		r, err := a.currentRelease()
		if err != nil {
			internal(w, err)
			return
		}
		writeJSON(w, 200, map[string]any{"release": r})
	}))
	mux.HandleFunc("POST /admin/api/release", a.admin(a.handleUploadRelease))
	mux.HandleFunc("POST /admin/api/release/meta", a.admin(a.handleReleaseMeta))
}

// serveAPK sends the published APK (also used by the public download page).
func (a *App) serveAPK(w http.ResponseWriter, r *http.Request) {
	f, err := os.Open(a.releaseAPK())
	if errors.Is(err, os.ErrNotExist) {
		writeErr(w, 404, "no_release")
		return
	}
	if err != nil {
		internal(w, err)
		return
	}
	defer f.Close()
	st, _ := f.Stat()
	// A large file on a slow phone connection needs more than the server-wide timeout.
	_ = http.NewResponseController(w).SetWriteDeadline(time.Now().Add(30 * time.Minute))
	w.Header().Set("Content-Type", "application/vnd.android.package-archive")
	w.Header().Set("Content-Disposition", `attachment; filename="TulporVPN.apk"`)
	http.ServeContent(w, r, "TulporVPN.apk", st.ModTime(), f) // supports Range (resume)
}

// handleReleaseMeta changes the notes / required flag of the current release.
func (a *App) handleReleaseMeta(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Notes    string
		Required bool
	}
	if !readJSON(w, r, &in) {
		return
	}
	cur, err := a.currentRelease()
	if err != nil || cur == nil {
		writeErr(w, 404, "no_release")
		return
	}
	cur.Notes, cur.Required = cleanNotes(in.Notes), in.Required
	if err := a.saveReleaseMeta(*cur); err != nil {
		internal(w, err)
		return
	}
	writeJSON(w, 200, map[string]any{"release": cur})
}

func cleanNotes(s string) string {
	s = strings.TrimSpace(strings.ReplaceAll(s, "\r", ""))
	if len(s) > 2000 {
		s = s[:2000]
	}
	return s
}

func (a *App) handleUploadRelease(w http.ResponseWriter, r *http.Request) {
	_ = http.NewResponseController(w).SetReadDeadline(time.Now().Add(30 * time.Minute))
	if err := os.MkdirAll(a.releaseDir(), 0o700); err != nil {
		internal(w, err)
		return
	}
	tmp, err := os.CreateTemp(a.releaseDir(), "upload-*.apk")
	if err != nil {
		internal(w, err)
		return
	}
	defer os.Remove(tmp.Name())
	h := sha256.New()
	n, err := io.Copy(io.MultiWriter(tmp, h), http.MaxBytesReader(w, r.Body, maxReleaseBytes))
	tmp.Close()
	if err != nil {
		writeErr(w, 413, "upload_failed")
		return
	}

	// The version comes from the APK itself, so it cannot be mistyped.
	pkg, err := apk.OpenFile(tmp.Name())
	if err != nil {
		writeErr(w, 415, "not_an_apk")
		return
	}
	man := pkg.Manifest()
	name := pkg.PackageName()
	code, _ := man.VersionCode.Int32()
	version, _ := man.VersionName.String()
	pkg.Close()
	if name != a.appPackage() {
		writeErr(w, 400, "wrong_package")
		return
	}
	if cur, _ := a.currentRelease(); cur != nil && int(code) <= cur.VersionCode {
		writeErr(w, 409, "version_not_newer")
		return
	}
	if err := os.Rename(tmp.Name(), a.releaseAPK()); err != nil {
		internal(w, err)
		return
	}
	rel := Release{
		VersionCode: int(code), VersionName: version,
		Notes: cleanNotes(r.URL.Query().Get("notes")), Required: r.URL.Query().Get("required") == "1",
		Size: n, SHA256: hex.EncodeToString(h.Sum(nil)), UploadedAt: a.now().UTC(),
	}
	if err := a.saveReleaseMeta(rel); err != nil {
		internal(w, err)
		return
	}
	logf("published app %s (%d), %d bytes", rel.VersionName, rel.VersionCode, rel.Size)
	writeJSON(w, 200, map[string]any{"release": rel})
}

// appPackage is the expected Android package; tests override it.
func (a *App) appPackage() string {
	if a.cfg.AppPackage != "" {
		return a.cfg.AppPackage
	}
	return appPackage
}
