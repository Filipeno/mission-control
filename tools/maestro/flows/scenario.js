// Runs on the PC: picks what the fake server shows (see fake-pi.py).
http.post('http://127.0.0.1:8780/fixture/scenario/' + NAME, { body: '{}' })
