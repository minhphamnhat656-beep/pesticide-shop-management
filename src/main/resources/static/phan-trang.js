// Phân trang 10 dòng cho bảng có class "trang". Dòng bị ẩn vẫn được gửi cùng form.
document.querySelectorAll('table.trang').forEach(bang => {
  let muc = [...bang.querySelectorAll('tbody[data-nhom]')];       // mỗi đơn hàng là 1 mục
  if (!muc.length) muc = [...bang.rows].filter(r => !r.querySelector('th'));
  const soTrang = Math.ceil(muc.length / 10);
  if (soTrang < 2) return;
  const thanh = document.createElement('p'), chu = document.createElement('b');
  const nut = t => { const b = document.createElement('button'); b.type = 'button'; b.textContent = t; return b; };
  const truoc = nut('← Trước'), sau = nut('Sau →');
  let trang = 0;
  const hien = n => {
    trang = Math.max(0, Math.min(n, soTrang - 1));
    muc.forEach((m, i) => m.hidden = Math.floor(i / 10) !== trang);
    chu.textContent = ` Trang ${trang + 1}/${soTrang} `;
    truoc.disabled = trang === 0; sau.disabled = trang === soTrang - 1;
  };
  truoc.onclick = () => hien(trang - 1);
  sau.onclick = () => hien(trang + 1);
  // Ô nhập sai nằm ở trang khác thì chuyển tới trang đó
  bang.addEventListener('invalid', e => hien(Math.floor(muc.findIndex(m => m.contains(e.target)) / 10)), true);
  thanh.append(truoc, chu, sau);
  bang.after(thanh);
  hien(0);
});
