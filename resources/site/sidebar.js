// Sidebar cards collapse when their header is clicked; which are collapsed persists (localStorage).
// Called from an inline script at the end of the sidebar, so collapsed cards never flash open.

var thirdmindSidebarKey = 'thirdmind-collapsed';

function thirdmindCollapsed() {
    try { return JSON.parse(localStorage.getItem(thirdmindSidebarKey)) || {}; } catch (e) { return {}; }
}

function thirdmindSidebar() {
    var saved = thirdmindCollapsed();
    document.querySelectorAll('.sidebar > .card').forEach(function (card) {
        var header = card.querySelector('.card-header');
        if (!header || card.dataset.fixed) return;              // eg Search: always open
        var key = card.dataset.card || header.textContent.trim();
        if (saved[key]) card.classList.add('collapsed');
        header.addEventListener('click', function (e) {
            if (e.target.closest('a, input')) return;      // links and the search box keep their own clicks
            var now = thirdmindCollapsed();
            if (card.classList.toggle('collapsed')) now[key] = true; else delete now[key];
            localStorage.setItem(thirdmindSidebarKey, JSON.stringify(now));
        });
    });
}
