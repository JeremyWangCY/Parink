import sys, zipfile
z = zipfile.ZipFile(sys.argv[1])
fake = [b"test-fake-key-123", b"fake-key-123"]
for i in z.infolist():
    d = z.read(i)
    hit = [f.decode() for f in fake if f in d]
    print(i.filename, len(d), "FAKE-PLAINTEXT" if hit else "clean",
          "| has pst-/Bearer:", (b"pst-" in d or b"Bearer" in d), "| has 'apiKey':", b"apiKey" in d)
print("manifest:")
print(z.read("gorp-export.json").decode()[:1500])
