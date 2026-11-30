package main

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"io"
	"net/http"
	"os"
	"testing"
)

func TestReleaseUploadAndDownload(t *testing.T) {
	app, _, srv := newTestApp(t)
	app.cfg.AppPackage = "com.example.helloworld" // the fixture APK (versionCode 1)
	apkBytes, err := os.ReadFile("testdata/helloworld.apk")
	if err != nil {
		t.Fatal(err)
	}
	upload := func(body []byte, query string, admin bool) (int, map[string]any) {
		req, _ := http.NewRequest("POST", srv.URL+"/admin/api/release"+query, bytes.NewReader(body))
		if admin {
			req.SetBasicAuth("admin", "admin-secret-123")
		}
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		defer resp.Body.Close()
		out := map[string]any{}
		json.NewDecoder(resp.Body).Decode(&out)
		return resp.StatusCode, out
	}
	latest := func() map[string]any {
		resp, err := http.Get(srv.URL + "/api/app/latest")
		if err != nil {
			t.Fatal(err)
		}
		defer resp.Body.Close()
		out := map[string]any{}
		json.NewDecoder(resp.Body).Decode(&out)
		return out
	}

	if latest()["available"] != false {
		t.Fatal("release available before upload")
	}
	if resp, _ := http.Get(srv.URL + "/api/app/download"); resp.StatusCode != 404 {
		t.Fatalf("download before upload: %d", resp.StatusCode)
	}
	if code, _ := upload(apkBytes, "", false); code != 401 {
		t.Fatalf("upload without admin: %d", code)
	}
	if code, _ := upload([]byte("definitely not a zip file"), "", true); code != 415 {
		t.Fatalf("garbage accepted: %d", code)
	}
	app.cfg.AppPackage = "uz.tulpor.vpn"
	if code, out := upload(apkBytes, "", true); code != 400 || out["error"] != "wrong_package" {
		t.Fatalf("foreign package accepted: %d %v", code, out)
	}
	app.cfg.AppPackage = "com.example.helloworld"

	code, out := upload(apkBytes, "?notes=Tezroq+ulanish&required=1", true)
	if code != 200 {
		t.Fatalf("upload: %d %v", code, out)
	}
	rel := latest()["release"].(map[string]any)
	sum := sha256.Sum256(apkBytes)
	if rel["versionCode"].(float64) != 1 || rel["versionName"] != "1.0" || rel["notes"] != "Tezroq ulanish" ||
		rel["required"] != true || rel["sha256"] != hex.EncodeToString(sum[:]) || rel["size"].(float64) != float64(len(apkBytes)) {
		t.Fatalf("release metadata: %v", rel)
	}

	resp, _ := http.Get(srv.URL + "/api/app/download")
	got, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	if !bytes.Equal(got, apkBytes) || resp.Header.Get("Content-Type") != "application/vnd.android.package-archive" {
		t.Fatal("downloaded APK differs")
	}
	// Resume support (Range) for big files on unstable connections.
	req, _ := http.NewRequest("GET", srv.URL+"/api/app/download", nil)
	req.Header.Set("Range", "bytes=100-199")
	resp, _ = http.DefaultClient.Do(req)
	part, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	if resp.StatusCode != 206 || !bytes.Equal(part, apkBytes[100:200]) {
		t.Fatalf("range: %d", resp.StatusCode)
	}

	// Same (or older) version cannot replace the current release.
	if code, out := upload(apkBytes, "", true); code != 409 || out["error"] != "version_not_newer" {
		t.Fatalf("re-upload of same version: %d %v", code, out)
	}

	// Notes / required can be edited without re-uploading.
	b, _ := json.Marshal(map[string]any{"notes": "Yangi", "required": false})
	req, _ = http.NewRequest("POST", srv.URL+"/admin/api/release/meta", bytes.NewReader(b))
	req.SetBasicAuth("admin", "admin-secret-123")
	resp, _ = http.DefaultClient.Do(req)
	resp.Body.Close()
	if rel := latest()["release"].(map[string]any); rel["notes"] != "Yangi" || rel["required"] != false {
		t.Fatalf("meta not updated: %v", rel)
	}
}
