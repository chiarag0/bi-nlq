async function sendQuery() {

    const query = document.getElementById("queryInput").value;

    const sqlBox = document.getElementById("sqlBox");

    const resultsDiv = document.getElementById("results");

    const errorBox = document.getElementById("errorBox");

    const loading = document.getElementById("loading");

    const chainOfThoughtBox = document.getElementById("chainOfThoughtBox");

    const cot = document.getElementById("cot");

    const generatedSql = document.getElementById("generatedSql");

    const resultsBox = document.getElementById("resultsBox");

    if (!query) {
        errorBox.innerText = "Write a question before running!";
        errorBox.classList.remove("hidden");
        return;
    }


    // reset UI
    generatedSql.classList.add("hidden");
    sqlBox.innerText = "";

    resultsBox.classList.add("hidden");
    resultsDiv.innerHTML = "";

    errorBox.classList.add("hidden");

    chainOfThoughtBox.classList.add("hidden");
    cot.innerText = "";

    loading.classList.remove("hidden");

    try {

        const response = await fetch("/api/nlq/query", {

            method: "POST",

            headers: {
                "Content-Type": "application/json"
            },

            body: JSON.stringify({
                nlQuery: query
            })
        });

        // da json -> a oggetto js
        const data = await response.json();

        console.log("DATA:", data);
        console.log("ERROR:", data.error);
        console.log("CHAIN OF THOUGHT:", data.chainOfThought);

        loading.classList.add("hidden");

        // errore backend
        if (data.error) {

            chainOfThoughtBox.classList.remove("hidden");
            cot.innerText = data.chainOfThought;

            errorBox.innerText = data.error;

            errorBox.classList.remove("hidden");

            return;
        }

        generatedSql.classList.remove("hidden");

        resultsBox.classList.remove("hidden");

        chainOfThoughtBox.classList.remove("hidden");
        cot.innerText = data.chainOfThought;

        // sql
        sqlBox.innerText = data.sqlQuery;

        // risultati
        renderTable(data.results);

    } catch (error) {

        loading.classList.add("hidden");

        errorBox.innerText =
            "Frontend error: " + error;

        errorBox.classList.remove("hidden");
    }
}


function renderTable(results) {

    const resultsDiv =
        document.getElementById("results");

    if (!results || results.length === 0) {

        resultsDiv.innerHTML =
            "<p>No results found</p>";

        return;
    }

    const table = document.createElement("table");

    const columns = Object.keys(results[0]);

    // header
    const thead = document.createElement("thead");

    const headerRow = document.createElement("tr");



    columns.forEach(column => {

        const th = document.createElement("th");

        th.innerText = column;

        headerRow.appendChild(th);
    });

    thead.appendChild(headerRow);

    table.appendChild(thead);

    // body
    const tbody = document.createElement("tbody");

    results.forEach(row => {

        const tr = document.createElement("tr");

        columns.forEach(column => {

            const td = document.createElement("td");

            const value = row[column];

            // le colonne jsonb arrivano come oggetto/array JS:
            // la conversione implicita a stringa darebbe "[object Object]",
            // quindi le serializziamo esplicitamente in JSON leggibile
            if (value !== null && typeof value === "object") {
                td.innerText = JSON.stringify(value);
            } else {
                td.innerText = value;
            }

            tr.appendChild(td);
        });

        tbody.appendChild(tr);
    });

    table.appendChild(tbody);

    resultsDiv.appendChild(table);
}
