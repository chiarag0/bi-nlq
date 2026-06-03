async function sendQuery() {

    const query = document.getElementById("queryInput").value;

    const sqlBox = document.getElementById("sqlBox");

    const resultsDiv = document.getElementById("results");

    const errorBox = document.getElementById("errorBox");

    const loading = document.getElementById("loading");

    // reset UI
    sqlBox.innerText = "";

    resultsDiv.innerHTML = "";

    errorBox.classList.add("hidden");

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

        const data = await response.json();

        loading.classList.add("hidden");

        // errore backend
        if (data.error) {

            errorBox.innerText = data.error;

            errorBox.classList.remove("hidden");

            return;
        }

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

    // colonne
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

            td.innerText = row[column];

            tr.appendChild(td);
        });

        tbody.appendChild(tr);
    });

    table.appendChild(tbody);

    resultsDiv.appendChild(table);
}