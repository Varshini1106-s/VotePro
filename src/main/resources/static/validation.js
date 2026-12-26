const fields = new Map();
const rules = {
    name: {
        partial: /^(?:\p{L}[\p{L}\p{M}]*(?:[.'’ -] *\p{L}[\p{L}\p{M}]*)*(?:[.'’ -] *)?)?$/u,
        complete: /^\p{L}[\p{L}\p{M}]*(?:[.'’ -] *\p{L}[\p{L}\p{M}]*)*\.?$/u,
        message: 'Use 2–100 characters with letters, spaces, periods, apostrophes or hyphens.'
    },
    voterId: {
        partial: /^(?:[A-Za-z]{0,2}|[A-Za-z]{3}\d{0,7})$/,
        complete: /^[A-Z]{3}\d{7}$/,
        message: 'Use 3 letters followed by 7 digits (ABC1234567).'
    },
    aadharId: {
        partial: /^\d*$/, complete: /^\d{12}$/,
        message: 'Aadhaar requires exactly 12 digits.'
    },
    phone: {
        partial: /^(?:[6-9]\d*)?$/, complete: /^[6-9]\d{9}$/,
        message: 'Use 10 digits starting with 6, 7, 8 or 9.'
    },
    dob: {message: 'Enter a valid birth date from 1900 onward. You must be at least 18.'},
    password: {partial: /^[^\r\n]*$/, message: 'Enter a nonblank password of 8–128 characters.'}
};
rules.confirmPassword = rules.password;

function latestBirthDate() {
    const today = new Date();
    const year = today.getFullYear() - 18, month = today.getMonth();
    const day = Math.min(today.getDate(), new Date(year, month + 1, 0).getDate());
    return new Date(Date.UTC(year, month, day)).toISOString().slice(0, 10);
}

function bindField(field) {
    const id = field.id, rule = rules[id];
    const group = field.closest('.form-group');
    const label = group.querySelector('label');
    label.htmlFor = id;
    const confirm = id === 'confirmPassword';
    const date = id === 'dob';
    if (date) field.max = latestBirthDate();
    let counter;
    if (['voterId','aadharId','phone'].includes(id)) {
        counter = document.createElement('span');
        counter.className = 'field-count';
        label.append(counter);
    }
    let warning = group.querySelector('.field-error, #matchLabel');
    if (!warning) {
        warning = document.createElement('div');
        warning.className = 'field-error';
        warning.id = id + 'Err';
        (field.closest('.input-wrap') || field).after(warning);
    }
    warning.setAttribute('aria-live','polite');
    field.setAttribute('aria-describedby', warning.id);
    let previous = '', start = 0, end = 0;

    function render(error = '', required = false) {
        const value = field.value;
        if (counter) counter.textContent = value.length + '/' + field.maxLength;
        if (date && required && field.max !== latestBirthDate()) field.max = latestBirthDate();
        let valid = date ? !!value && field.validity.valid :
            value.length <= field.maxLength && !!value.trim() && (id === 'name' ? value.trim() : value).length >= field.minLength &&
            (!rule.complete || rule.complete.test(id === 'name' ? value.trim() : value));
        if (confirm && value !== document.getElementById('password').value) {
            valid = false;
            if (value && !error) error = 'Passwords do not match.';
        }
        if (!valid && !error && (required || (date && field.validity.badInput))) error = rule.message;
        field.classList.toggle('valid', valid && !error);
        field.classList.toggle('error-field', !!error);
        field.setAttribute('aria-invalid', String(!!error));
        if (confirm) {
            document.getElementById('matchDot').className = 'match-dot' + (error ? ' nomatch' : valid ? ' match' : '');
            warning.textContent = error || (valid ? 'Passwords match ✓' : 'Passwords will be compared here');
            warning.style.color = error ? 'var(--red)' : valid ? 'var(--green)' : 'rgba(245,240,232,.4)';
        } else {
            warning.textContent = error;
            warning.classList.toggle('show', !!error);
        }
        return valid && !error;
    }

    function problem(value) {
        if (date) return value && (value < field.min || value > field.max) ? rule.message : '';
        if (value.length > field.maxLength) return 'Maximum length is ' + field.maxLength + ' characters.';
        return rule.partial.test(value) ? '' : rule.message;
    }

    // Check the entire proposed edit, including replacements, before native maxlength can truncate it.
    function checkEdit(event, text) {
        if (text == null || event.isComposing) return;
        const next = field.value.slice(0, field.selectionStart) + text + field.value.slice(field.selectionEnd);
        const error = problem(next);
        if (error) {
            event.preventDefault();
            render(error);
        }
    }
    if (date) {
        field.addEventListener('paste', e => {
            const text = e.clipboardData?.getData('text/plain');
            if (text == null) return;
            e.preventDefault();
            const probe = document.createElement('input');
            probe.type = 'date';
            probe.value = text;
            if (!probe.value || problem(probe.value)) return render(rule.message);
            field.value = probe.value;
            sync();
        });
    } else {
        field.addEventListener('keydown', e => {
            if (!e.ctrlKey && !e.metaKey && !e.altKey && e.key.length === 1) checkEdit(e, e.key);
        });
        field.addEventListener('paste', e => checkEdit(e, e.clipboardData?.getData('text/plain')));
        field.addEventListener('beforeinput', e => {
            start = field.selectionStart;
            end = field.selectionEnd;
            if (e.inputType.startsWith('insert')) checkEdit(e, e.data ?? e.dataTransfer?.getData('text/plain'));
        });
    }

    // Autofill, composition and native date controls can bypass cancelable beforeinput.
    function sync(required = false) {
        // Native date editors emit years 0002, 0020 and 0200 while typing 2000.
        // Keep the last accepted date until the year is complete or editing ends.
        if (date && !required && field.value.startsWith('0')) return render();
        if (date && field.validity.badInput) {
            if (required) field.value = previous;
            return render(rule.message);
        }
        const error = problem(field.value);
        if (error) {
            field.value = previous;
            if (!date) field.setSelectionRange(start, end);
        } else if (id === 'name') {
            const capitalize = text => text.replace(/(^|[ .'’-])\p{L}/gu, initial => initial.toUpperCase());
            const value = field.value;
            const formatted = capitalize(value);
            if (formatted.length > field.maxLength) {
                field.value = previous;
                field.setSelectionRange(start, end);
                return render(problem(formatted));
            }
            if (formatted !== value) {
                const from = capitalize(value.slice(0, field.selectionStart)).length;
                const to = capitalize(value.slice(0, field.selectionEnd)).length;
                const direction = field.selectionDirection;
                field.value = formatted;
                field.setSelectionRange(from, to, direction);
            }
        } else if (id === 'voterId' && /[a-z]/.test(field.value)) {
            const from = field.selectionStart, to = field.selectionEnd;
            field.value = field.value.toUpperCase();
            field.setSelectionRange(from, to);
        }
        previous = field.value;
        if (id === 'password') fields.get('confirmPassword')?.render();
        return render(error, required);
    }
    field.addEventListener('input', e => { if (!e.isComposing) sync(); }, true);
    field.addEventListener('compositionend', () => sync());
    field.addEventListener('change', () => { if (field.value !== previous) sync(); });
    field.addEventListener('blur', () => {
        if (date && (field.validity.badInput || field.value.startsWith('0'))) sync(true);
        else if (!field.classList.contains('error-field')) render('', true);
    });
    fields.set(id, {render, sync});
    sync();
}

document.querySelectorAll('.form-group input').forEach(bindField);
function validateFields() {
    return Array.from(fields.values(), field => field.sync(true)).every(Boolean);
}
