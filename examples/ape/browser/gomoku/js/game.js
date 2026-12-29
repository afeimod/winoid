const board = document.querySelector('canvas'), ctx = board.getContext('2d');
const moves = [], undo = document.querySelector('#undo');
let game, finished;
function draw(){
  game = new exports.GomokuBoard(15,15,5,false);
  ctx.fillStyle='#edc886';ctx.fillRect(0,0,900,900);
  ctx.lineWidth=2;ctx.strokeStyle='#835b33';ctx.beginPath();
  for(let k=30;k<900;k+=60){
    ctx.moveTo(30,k);ctx.lineTo(870,k);ctx.moveTo(k,30);ctx.lineTo(k,870);
  }
  ctx.stroke();
  function dot(x,y,r,fill){
    ctx.beginPath();ctx.arc(30+x*60,30+y*60,r,0,Math.PI*2);ctx.fillStyle=fill;ctx.fill();
  }
  for(const [x,y] of [[3,3],[11,3],[7,7],[3,11],[11,11]])dot(x,y,6,'#6a411b');
  moves.forEach(([x,y],i)=>{
    game.setStone(x,y,1+i%2);
    const stone=ctx.createRadialGradient(x*60+20,y*60+20,2,x*60+30,y*60+30,27);
    stone.addColorStop(0,i%2?'#ffffff':'#616872');stone.addColorStop(1,i%2?'#dfded5':'#101319');
    dot(x,y,27,'#714e30');dot(x,y,26,stone);
  });
  const n=moves.length, last=moves[n-1];
  const won=last && game.hasWon(n%2?1:2,...last);
  if(won)for(const point of game.getWinningCombination())dot(...point,7,'#ef523d');
  else if(last)dot(...last,6,'#ef523d');
  finished=won || game.isTie();undo.disabled=!n;
  document.querySelector('strong').textContent=won?(n%2?'黑棋胜':'白棋胜'):finished?'和棋':(n%2?'白棋':'黑棋')+' · 第 '+(n+1)+' 手';
}
board.onclick=event=>{
  const rect=board.getBoundingClientRect();
  const x=Math.floor((event.clientX-rect.left)*15/rect.width),y=Math.floor((event.clientY-rect.top)*15/rect.height);
  if(finished||x<0||x>=15||y<0||y>=15||!game.isPositionEmpty(x,y))return;
  moves.push([x,y]);draw();
};
undo.onclick=()=>{moves.pop();draw();};
document.querySelector('#reset').onclick=()=>{moves.length=0;draw();};
draw();
