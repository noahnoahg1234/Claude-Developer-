// Claude Dev self-extracting archive.
//
// Claude Dev's file packer puts this program in front of a zip archive and adds a
// 24-byte trailer: "CDSFX001", then the zip's offset and length (little-endian).
// Run it and it unpacks the files into a folder next to itself.
package main

import (
	"archive/zip"
	"bufio"
	"bytes"
	"encoding/binary"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
)

var magic = []byte("CDSFX001")

type meta struct {
	Title string `json:"title"`
	Run   string `json:"run"`
}

func main() {
	out := flag.String("o", "", "folder to extract into (default: next to this program)")
	yes := flag.Bool("y", false, "don't wait for Enter or open anything afterwards")
	list := flag.Bool("l", false, "list the files instead of extracting")
	flag.Parse()
	err := run(*out, *yes, *list)
	if err != nil {
		fmt.Println("Error:", err)
	}
	if !*yes {
		pause()
	}
	if err != nil {
		os.Exit(1)
	}
}

func run(outDir string, yes, list bool) error {
	exe, err := os.Executable()
	if err != nil {
		return err
	}
	f, err := os.Open(exe)
	if err != nil {
		return err
	}
	defer f.Close()
	st, err := f.Stat()
	if err != nil {
		return err
	}
	if st.Size() < 24 {
		return errors.New("this program has no files attached")
	}
	tail := make([]byte, 24)
	if _, err := f.ReadAt(tail, st.Size()-24); err != nil {
		return err
	}
	if !bytes.Equal(tail[:8], magic) {
		return errors.New("this program has no files attached")
	}
	off := int64(binary.LittleEndian.Uint64(tail[8:16]))
	size := int64(binary.LittleEndian.Uint64(tail[16:24]))
	if off < 0 || size <= 0 || off+size > st.Size()-24 {
		return errors.New("the attached files are damaged")
	}
	z, err := zip.NewReader(io.NewSectionReader(f, off, size), size)
	if err != nil {
		return fmt.Errorf("the attached files are damaged: %v", err)
	}
	var m meta
	_ = json.Unmarshal([]byte(z.Comment), &m)
	name := strings.TrimSuffix(filepath.Base(exe), filepath.Ext(exe))
	if m.Title == "" {
		m.Title = name
	}
	fmt.Println(m.Title)
	fmt.Println(strings.Repeat("=", len([]rune(m.Title))))

	if list {
		for _, e := range z.File {
			fmt.Printf("%10d  %s\n", e.UncompressedSize64, e.Name)
		}
		return nil
	}

	if outDir == "" {
		outDir = filepath.Join(filepath.Dir(exe), name)
	}
	dest, err := filepath.Abs(outDir)
	if err != nil {
		return err
	}
	if err := os.MkdirAll(dest, 0o755); err != nil {
		return err
	}
	fmt.Println("Extracting to", dest)
	files := 0
	for _, e := range z.File {
		target := filepath.Join(dest, filepath.FromSlash(e.Name))
		if target != dest && !strings.HasPrefix(target, dest+string(os.PathSeparator)) {
			return fmt.Errorf("refused an unsafe path: %s", e.Name)
		}
		if e.FileInfo().IsDir() {
			if err := os.MkdirAll(target, 0o755); err != nil {
				return err
			}
			continue
		}
		if err := os.MkdirAll(filepath.Dir(target), 0o755); err != nil {
			return err
		}
		if err := extract(e, target); err != nil {
			return fmt.Errorf("%s: %v", e.Name, err)
		}
		files++
	}
	fmt.Printf("Done: %d file(s).\n", files)

	if m.Run != "" {
		target := filepath.Join(dest, filepath.FromSlash(m.Run))
		fmt.Println("Opening", m.Run)
		return open(target, dest)
	}
	if !yes && runtime.GOOS == "windows" {
		_ = exec.Command("explorer", dest).Start()
	}
	return nil
}

func extract(e *zip.File, target string) error {
	r, err := e.Open()
	if err != nil {
		return err
	}
	defer r.Close()
	w, err := os.OpenFile(target, os.O_CREATE|os.O_WRONLY|os.O_TRUNC, 0o755)
	if err != nil {
		return err
	}
	if _, err := io.Copy(w, r); err != nil {
		w.Close()
		return err
	}
	if err := w.Close(); err != nil {
		return err
	}
	_ = os.Chtimes(target, e.Modified, e.Modified)
	return nil
}

// open runs a program, or opens a document with its default app.
func open(target, dir string) error {
	var c *exec.Cmd
	switch runtime.GOOS {
	case "windows":
		c = exec.Command("cmd", "/c", "start", "", target)
	case "darwin":
		c = exec.Command("open", target)
	default:
		c = exec.Command("xdg-open", target)
	}
	c.Dir = dir
	return c.Start()
}

func pause() {
	if fi, err := os.Stdin.Stat(); err == nil && fi.Mode()&os.ModeCharDevice != 0 {
		fmt.Print("\nPress Enter to close.")
		bufio.NewReader(os.Stdin).ReadString('\n')
	}
}
