// What the app has answered so far, as "id=what,...".
output.answers = json(http.get('http://127.0.0.1:8780/fixture/answers').body).answers
